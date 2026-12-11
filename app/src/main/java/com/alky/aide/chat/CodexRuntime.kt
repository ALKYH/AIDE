package com.alky.aide

import android.content.Context
import android.os.Build
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

internal data class RuntimeFile(val name: String, val size: Long, val hash: String) {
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

internal data class CodexPack(val tag: String, val archive: RuntimeFile, val libraries: List<RuntimeFile>) {
    val urls: List<String> get() {
        val origin = "https://github.com/ALKYH/AIDE/releases/download/$tag/${archive.name}"
        return listOf(origin, "https://gh-proxy.com/$origin")
    }

    fun installed(dir: File) = libraries.all {
        val lib = File(dir, it.name)
        lib.isFile && lib.length() == it.size
    }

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
            fun file(name: String, info: JSONObject) = RuntimeFile(name, info.getLong("size"), info.getString("sha256"))
            val names = listOf("libc++_shared.so", "libaide_codex_android.so", "libaide_codex.so")
            require(libs.has(names[1]) && libs.has(names[2]) && libs.keys().asSequence().all { it in names })
            return CodexPack(catalog.getString("tag"), file(spec.getString("asset"), spec),
                names.filter(libs::has).map { file(it, libs.getJSONObject(it)) })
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

internal object CodexRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pending: Deferred<Unit>? = null
    val status = MutableStateFlow<ToolActivity?>(null)
    @Volatile private var catalog: JSONObject? = null

    fun pack(context: Context): CodexPack? {
        val json = catalog ?: context.assets.open("codex-engines.json").bufferedReader().use { JSONObject(it.readText()) }
            .also { catalog = it }
        // A translated ARM64 process on an x86 emulator needs the app's actual ABI.
        val abi = when (File(context.applicationInfo.nativeLibraryDir).name) {
            "arm64" -> "arm64-v8a"
            "arm" -> "armeabi-v7a"
            "x86_64" -> "x86_64"
            "x86" -> "x86"
            else -> (if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS).firstOrNull()
        }
        return abi?.let { CodexPack.read(json, it) }
    }

    private fun root(context: Context) = File(context.noBackupFilesDir, "codex-runtime")
    private fun dir(context: Context, pack: CodexPack) = File(root(context), pack.archive.hash)
    fun installed(context: Context, pack: CodexPack) = pack.installed(dir(context, pack))

    @Synchronized fun prepare(context: Context): Deferred<Unit> {
        pending?.takeUnless { it.isCompleted }?.let { return it }
        val app = context.applicationContext
        return scope.async {
            try {
                if (!codexPackaged(app)) {
                    val pack = pack(app) ?: error("当前设备架构尚无可用 Codex 引擎包")
                    if (!installed(app, pack)) install(app, pack)
                }
                status.value = ToolActivity("引擎已就绪")
            } catch (e: Exception) {
                status.value = ToolActivity(e.localizedMessage ?: "引擎下载失败")
                throw e
            }
        }.also { pending = it }
    }

    private fun install(context: Context, pack: CodexPack) {
        val folder = root(context)
        check(folder.isDirectory || folder.mkdirs()) { "无法创建引擎目录" }
        val target = dir(context, pack)
        val stage = File(folder, "staging")
        val archive = File(folder, "download.zip")
        try {
            if (stage.exists()) check(stage.deleteRecursively())
            if (archive.exists()) check(archive.delete())
            check(stage.mkdir())
            require(folder.usableSpace >= pack.archive.size + pack.libraries.sumOf { it.size }) { "设备空间不足，无法安装 Codex" }
            fetchCodexArchive(pack.urls) { url ->
                val label = "正在下载 · " + URL(url).host
                status.value = ToolActivity(label, total = pack.archive.size, busy = true)
                archive.outputStream().buffered().use { out ->
                    ToolDownloads.download(url, pack.archive.hash, pack.archive.size, out) { received, total ->
                        status.value = ToolActivity(label, received, total, true)
                    }
                }
            }
            status.value = ToolActivity("正在校验并安装 Codex", busy = true)
            pack.unpack(archive, stage)
            if (target.exists()) check(target.deleteRecursively())
            check(stage.renameTo(target)) { "无法保存 Codex 引擎" }
            folder.listFiles()?.filter { it.isDirectory && it != target }?.forEach { it.deleteRecursively() }
        } finally {
            archive.delete()
            stage.deleteRecursively()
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
        val pack = pack(context) ?: error("当前架构不支持 Codex")
        val folder = dir(context, pack)
        for (lib in pack.libraries) {
            val file = File(folder, lib.name)
            if (!lib.matches(file)) {
                file.delete()
                error("本地 Codex 库校验失败，请重试以重新下载")
            }
        }
        for (lib in pack.libraries) {
            if (lib.name == "libaide_codex.so") configure()
            System.load(File(folder, lib.name).absolutePath)
        }
    }
}
