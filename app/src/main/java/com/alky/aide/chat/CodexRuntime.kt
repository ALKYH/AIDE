package com.alky.aide

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

internal data class RuntimeFile(val name: String, val size: Long, val hash: String) {
    // A document provider need not expose a size. Never copy beyond the pinned archive.
    fun receive(input: InputStream, target: File, progress: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        target.outputStream().buffered().use { out ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                received += count
                require(count > 0 && received <= size) { "离线引擎包大小不匹配" }
                digest.update(buffer, 0, count)
                out.write(buffer, 0, count)
                progress(received)
            }
        }
        require(received == size) { "离线引擎包不完整" }
        require(digest.digest().joinToString("") { "%02x".format(it) } == hash) { "离线引擎包 SHA-256 校验失败" }
    }

    fun matches(file: File): Boolean {
        if (!file.isFile || file.length() != size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == hash
    }
}

internal data class CodexPack(val tag: String, val archive: RuntimeFile, val libraries: List<RuntimeFile>,
                              val release:String?=null) {
    val urls: List<String> get() {
        val origin = "https://github.com/ALKYH/AIDE/releases/download/${release ?: tag}/${archive.name}"
        return listOf(origin, "https://gh-proxy.com/$origin")
    }

    fun installed(dir: File) = libraries.all {
        val lib = File(dir, it.name)
        lib.isFile && lib.length() == it.size
    }

    fun verified(dir: File) = installed(dir) && libraries.all { it.matches(File(dir, it.name)) }

    fun unpack(zip: File, dir: File) {
        ZipFile(zip).use { reader ->
            for (lib in libraries) {
                val entry = reader.getEntry(lib.name) ?: error("引擎包缺少 ${lib.name}")
                require(entry.size == lib.size) { "库大小不匹配：${lib.name}" }
                val output = File(dir, lib.name)
                reader.getInputStream(entry).use { input ->
                    output.outputStream().buffered().use { out -> input.copyTo(out, 65536) }
                }
                require(lib.matches(output)) { "库校验失败：${lib.name}" }
                check(output.setReadOnly()) { "无法将引擎库设为只读" }
            }
        }
    }

    companion object {
        fun read(catalog: JSONObject, abi: String): CodexPack? {
            val spec = catalog.getJSONObject("packs").optJSONObject(abi) ?: return null
            val libs = spec.getJSONObject("libraries")
            fun file(name: String, info: JSONObject) = RuntimeFile(name, info.getLong("size"), info.getString("sha256")).also {
                require(it.size > 0 && it.hash.matches(Regex("[a-f0-9]{64}"))) { "无效的引擎清单" }
            }
            val names = listOf("libc++_shared.so", "libaide_codex_android.so", "libaide_codex.so")
            require(libs.has(names[1]) && libs.has(names[2]) && libs.keys().asSequence().all { it in names })
            val release=catalog.optString("release").takeIf { it.isNotEmpty() }
            val tag=catalog.getString("tag")
            val asset=spec.getString("asset")
            val safe=Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}")
            require(safe.matches(tag) && safe.matches(asset) && (release==null || safe.matches(release)))
            return CodexPack(tag, file(asset, spec),
                names.filter(libs::has).map { file(it, libs.getJSONObject(it)) },release)
        }
    }
}

// Each source gets a fresh archive; extraction starts only after digest verification.
internal fun fetchCodexArchive(urls: List<String>, transfer: (String) -> Unit) {
    val failures = mutableListOf<String>()
    for (url in urls) {
        try {
            transfer(url)
            return
        } catch (e: IOException) {
            failures += "${URL(url).host} · ${e.localizedMessage}"
        } catch (e: IllegalArgumentException) {
            failures += "${URL(url).host} · ${e.localizedMessage}"
        } catch (e: IllegalStateException) {
            failures += "${URL(url).host} · ${e.localizedMessage}"
        }
    }
    throw IOException("Codex 下载失败\n" + failures.joinToString("\n"))
}

// Both producers verify the complete ZIP against the APK's catalog before unpacking.
// The service only observes hash-named directories published by the final rename.
internal fun CodexPack.installIn(folder: File, beforeSwitch: () -> Unit = {}, transfer: (File) -> Unit) {
    check(folder.isDirectory || folder.mkdirs()) { "无法创建引擎目录" }
    val target = File(folder, archive.hash)
    val stage = File(folder, "staging")
    val zip = File(folder, "download.zip")
    try {
        if (stage.exists()) check(stage.deleteRecursively())
        if (zip.exists()) check(zip.delete())
        check(stage.mkdir())
        require(folder.usableSpace >= archive.size + libraries.sumOf { it.size }) { "设备空间不足，无法安装 Codex" }
        transfer(zip)
        unpack(zip, stage)
        beforeSwitch()
        if (target.exists()) {
            if (verified(target)) return
            check(target.deleteRecursively()) { "无法替换损坏的引擎" }
        }
        check(stage.renameTo(target)) { "无法保存 Codex 引擎" }
    } finally {
        zip.delete()
        stage.deleteRecursively()
    }
}

internal object CodexRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pending: Deferred<Unit>? = null
    private val installing = Mutex()
    val status = MutableStateFlow<ToolActivity?>(null)
    @Volatile private var catalog: JSONObject? = null
    private var checked: Pair<CodexPack, List<Long>>? = null

    private fun legacyPack(context: Context): CodexPack? {
        val json = catalog ?: context.assets.open("codex-engines.json").bufferedReader().use { JSONObject(it.readText()) }
            .also { catalog = it }
        return abi(context)?.let { CodexPack.read(json, it) }
    }

    fun offlinePack(context: Context): CodexPack? {
        if (codexPackaged(context)) return null
        val selected = abi(context) ?: return null
        return runCatching {
            context.assets.open("codex-goals.json").bufferedReader().use {
                CodexPack.read(JSONObject(it.readText()), selected)
            }
        }.getOrNull()
    }

    // r2 is published in the app release that first shipped it. A manual-only
    // catalog has no release and must never cause a speculative download.
    fun downloadPack(context: Context) = offlinePack(context)?.takeIf { it.release!=null } ?: legacyPack(context)

    internal fun catalogs(context:Context) = listOfNotNull(offlinePack(context),legacyPack(context))
        .distinctBy {it.archive.hash}

    fun pack(context: Context) = catalogs(context).firstOrNull { installed(context,it) } ?: downloadPack(context)

    private fun abi(context: Context): String? {
        // A translated ARM64 process on an x86 emulator needs the app's actual ABI.
        return when (File(context.applicationInfo.nativeLibraryDir).name) {
            "arm64" -> "arm64-v8a"
            "arm" -> "armeabi-v7a"
            "x86_64" -> "x86_64"
            "x86" -> "x86"
            else -> (if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS).firstOrNull()
        }
    }

    private fun root(context: Context) = File(context.noBackupFilesDir, "codex-runtime")
    private fun dir(context: Context, pack: CodexPack) = File(root(context), pack.archive.hash)
    fun installed(context: Context, pack: CodexPack) = pack.installed(dir(context, pack))

    // Settings and prepare share a check for unchanged, read-only files. The separate
    // native service always rehashes every library immediately before System.load.
    private fun verifiedPack(context: Context, reuse: Boolean): CodexPack? =
        catalogs(context).firstOrNull { pack ->
            val directory = dir(context, pack)
            if (!pack.installed(directory)) return@firstOrNull false
            val stamp = pack to pack.libraries.map { File(directory, it.name).lastModified() }
            if (reuse && checked == stamp) return@firstOrNull true
            val valid = try { pack.verified(directory) } catch (_: IOException) { false }
            if (reuse && valid) checked = stamp
            valid
        }

    suspend fun installedPack(context: Context): CodexPack? = withContext(Dispatchers.IO) {
        installing.withLock { verifiedPack(context, reuse = true) }
    }

    /** Only remove this app's immutable catalog libraries, never model credentials or chats. */
    suspend fun removeDownloaded(context: Context) = withContext(Dispatchers.IO) {
        installing.withLock {
            checked = null
            catalogs(context).forEach { removeLibraries(context,it) }
            status.value = ToolActivity("已移除下载的 Codex 运行库")
        }
    }

    private fun removeLibraries(context:Context,pack:CodexPack) {
        val folder=dir(context,pack)
        check(!java.nio.file.Files.isSymbolicLink(root(context).toPath()) &&
            !java.nio.file.Files.isSymbolicLink(folder.toPath()))
        pack.libraries.forEach { lib -> java.nio.file.Files.deleteIfExists(File(folder,lib.name).toPath()) }
        if(folder.list()?.isEmpty()==true)java.nio.file.Files.deleteIfExists(folder.toPath())
    }

    // Only explicit maintenance upgrades an installed engine. Keep the previous
    // library available until the replacement has passed both digest checks.
    suspend fun update(context:Context)=withContext(Dispatchers.IO){
        installing.withLock {
            check(!codexPackaged(context))
            val next=checkNotNull(downloadPack(context))
            check(next.release!=null)
            val old=verifiedPack(context,reuse=true)
            if(old==next)return@withLock
            try{
                download(context,next)
                check(verifiedPack(context,reuse=false)==next){"Codex 更新校验失败"}
                checked=null
                if(old!=null && old.archive.hash!=next.archive.hash)removeLibraries(context,old)
                status.value=ToolActivity("引擎已就绪")
            }catch(error:Exception){
                status.value=ToolActivity(error.localizedMessage ?: "引擎更新失败")
                throw error
            }
        }
    }

    @Synchronized fun prepare(context: Context): Deferred<Unit> {
        pending?.takeUnless { it.isCompleted }?.let { return it }
        val app = context.applicationContext
        return scope.async { installing.withLock {
            try {
                if (!codexPackaged(app) && verifiedPack(app, reuse = true) == null) {
                    val pack = downloadPack(app) ?: error("当前设备架构没有可下载的 Codex 引擎，请先导入离线包")
                    download(app, pack)
                }
                status.value = ToolActivity("引擎已就绪")
            } catch (e: Exception) {
                status.value = ToolActivity(e.localizedMessage ?: "引擎下载失败")
                throw e
            }
        } }.also { pending = it }
    }

    suspend fun importArchive(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        require(uri.scheme == "content") { "请使用系统文件选择器打开离线引擎包" }
        val pack = offlinePack(app) ?: error("当前版本或架构不支持导入此引擎")
        installing.withLock {
            try {
                val label = "正在导入离线引擎"
                status.value = ToolActivity(label, total = pack.archive.size, busy = true)
                pack.installIn(root(app), beforeSwitch = { ensureActive() }) { zip ->
                    requireNotNull(app.contentResolver.openInputStream(uri)) { "无法读取离线包" }.use { input ->
                        var last = 0L
                        pack.archive.receive(input, zip) { bytes ->
                            ensureActive()
                            if (bytes - last >= 1048576) {
                                status.value = ToolActivity(label, bytes, pack.archive.size, true)
                                last = bytes
                            }
                        }
                    }
                    ensureActive()
                    status.value = ToolActivity("正在校验离线引擎", busy = true)
                }
                status.value = ToolActivity("已导入 · ${pack.tag}")
            } catch (e: CancellationException) {
                status.value = ToolActivity("已取消导入")
                throw e
            } catch (e: Exception) {
                status.value = ToolActivity("未导入离线引擎")
                throw e
            }
        }
    }

    private fun download(context: Context, pack: CodexPack) {
        // Always use the offline catalog for the APK asset. A legacy archive can
        // have the same filename but different library and archive digests.
        val offline = offlinePack(context)
        val bundled = offline?.let { context.offlineExtension(it.archive.name) }
        val selected = if (bundled == null) pack else checkNotNull(offline)
        bundled.use { stream ->
            selected.installIn(root(context)) { archive ->
                if (stream != null) {
                    val label = "正在部署随包提供的 Codex"
                    status.value = ToolActivity(label, total = selected.archive.size, busy = true)
                    var last = 0L
                    selected.archive.receive(stream, archive) { bytes ->
                        if (bytes - last >= 1048576) {
                            status.value = ToolActivity(label, bytes, selected.archive.size, true)
                            last = bytes
                        }
                    }
                } else fetchCodexArchive(pack.urls) { url ->
                    val label = "正在下载 · " + URL(url).host
                    status.value = ToolActivity(label, total = pack.archive.size, busy = true)
                    archive.outputStream().buffered().use { out ->
                        ToolDownloads.download(url, pack.archive.hash, pack.archive.size, out) { received, total ->
                            status.value = ToolActivity(label, received, total, true)
                        }
                    }
                }
                status.value = ToolActivity("正在校验并安装 Codex", busy = true)
            }
        }
    }

    // Runs once per private service process, before either JNI entry point is invoked.
    fun load(context: Context, configure: () -> Unit) {
        if (codexPackaged(context)) {
            System.loadLibrary("aide_codex_android")
            configure()
            System.loadLibrary("aide_codex")
            return
        }
        val pack = verifiedPack(context, reuse = false) ?: error("本地 Codex 库校验失败，请重试或重新导入")
        val folder = dir(context, pack)
        for (lib in pack.libraries) {
            if (lib.name == "libaide_codex.so") configure()
            System.load(File(folder, lib.name).absolutePath)
        }
    }
}
