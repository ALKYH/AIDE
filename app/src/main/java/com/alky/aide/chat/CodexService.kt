package com.alky.aide

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Base64
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject
import java.security.KeyStore
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

internal fun codexPackaged(context: Context): Boolean {
    val loader = context.classLoader as? dalvik.system.BaseDexClassLoader ?: return false
    return loader.findLibrary("aide_codex") != null && loader.findLibrary("aide_codex_android") != null
}

internal fun codexWorkDir(context: Context, projectKey: String? = null):File {
    if(projectKey==null)return File(context.noBackupFilesDir,"codex/work")
    require(projectKey.matches(Regex("[a-f0-9]{64}"))){"无效的项目存档"}
    return File(context.noBackupFilesDir,"codex-projects/$projectKey/work")
}

internal fun deleteCodexArchive(home:File) {
    val root=home.toPath()
    if(!java.nio.file.Files.exists(root,java.nio.file.LinkOption.NOFOLLOW_LINKS))return
    java.nio.file.Files.walkFileTree(root,object:java.nio.file.SimpleFileVisitor<java.nio.file.Path>(){
        override fun visitFile(file:java.nio.file.Path,attrs:java.nio.file.attribute.BasicFileAttributes):java.nio.file.FileVisitResult {
            java.nio.file.Files.delete(file)
            return java.nio.file.FileVisitResult.CONTINUE
        }
        override fun postVisitDirectory(dir:java.nio.file.Path,error:java.io.IOException?):java.nio.file.FileVisitResult {
            if(error!=null)throw error
            java.nio.file.Files.delete(dir)
            return java.nio.file.FileVisitResult.CONTINUE
        }
    })
}

// The downloadable 3.1 engine gives the model catalog precedence over feature
// flags. Keep its reasoning and context metadata but use Android dynamic tools.
internal fun installDirectCatalog(home: File, catalog: ByteArray) {
    val name = "codex-direct-models.json"
    val config = File(home, "config.toml")
    val setting = "model_catalog_json = \"$name\""
    val current = if (config.exists()) config.readText() else ""
    val existing = Regex("""(?m)^[ \t]*model_catalog_json\s*=.*""").find(current)
    if (existing != null && existing.value != setting) return
    fun replace(file: File, data: ByteArray) {
        val tmp = File.createTempFile("catalog", ".tmp", home)
        try {
            tmp.writeBytes(data)
            check(tmp.renameTo(file))
        } finally {
            tmp.delete()
        }
    }
    val target = File(home, name)
    if (!target.exists() || !target.readBytes().contentEquals(catalog)) replace(target, catalog)
    // Desktop bundled skills need a filesystem/exec host. AIDE's own skill
    // catalog is supplied per turn, including user revocation and approvals.
    val prefix = buildString {
        if (existing == null) appendLine(setting)
        // The Android Responses relay owns the retry budget. Do not multiply
        // attempts in the Rust provider or replay partially streamed responses.
        // App-server validates each config layer before merging JNI overrides.
        // Include the name in this layer, including on upgrades from the
        // short-lived retry-only config. Leave custom provider tables intact.
        val retrySetting = "model_providers.aide.request_max_retries = 0"
        if ("model_providers.aide" !in current ||
            (current.lineSequence().any { it == retrySetting } && "model_providers.aide.name" !in current)) {
            appendLine("model_providers.aide.name = \"AIDE\"")
        }
        if ("model_providers.aide" !in current) {
            appendLine(retrySetting)
            appendLine("model_providers.aide.stream_max_retries = 0")
        }
        if (!Regex("""(?m)^\s*(?:\[+\s*)?skills\b""").containsMatchIn(current))
            appendLine("skills.bundled.enabled = false")
    }
    if (prefix.isNotEmpty()) replace(config, (prefix + current).toByteArray())
}

// The embedded server accepts a single socket per process. Keep a parent waiting
// on operate_phone alive while its ephemeral device worker serves the tool.
class PhoneCodexService : CodexService()

open class CodexService : Service() {
    private external fun runServer(socketFd: Int): Int
    private external fun setRuntimeVariable(name: String, value: ByteArray): Boolean

    private fun configure(name: String, value: String) {
        val bytes = value.toByteArray()
        try {
            check(setRuntimeVariable(name, bytes)) { "无法配置 Codex 环境变量 $name" }
        } finally {
            bytes.fill(0)
        }
    }
    private var started = false
    @Suppress("DEPRECATION")
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == 1) {
            if (started) {
                message.data.getParcelable<ParcelFileDescriptor>("socket")?.use {
                    reportFailure(it, "Codex 正在处理另一轮请求")
                }
            } else {
                started = true
                serve(message)
            }
        }
        true
    })

    override fun onBind(intent: Intent): IBinder = messenger.binder

    @Suppress("DEPRECATION")
    private fun serve(message: Message) {
        val peer = message.data.getParcelable<ParcelFileDescriptor>("socket") ?: return
        val key = message.data.getString("key").orEmpty()
        val baseUrl = message.data.getString("baseUrl") ?: return
        val projectKey = message.data.getString("projectKey")
        val goals = message.data.getBoolean("goals")
        // Match the stack reservation used by the upstream app-server launcher.
        val stackBytes = 16L * 1024 * 1024
        Thread(null, Runnable {
            peer.use {
                try {
                    val work = codexWorkDir(this, projectKey)
                    check(work.isDirectory || work.mkdirs())
                    val home = work.parentFile!!.canonicalPath
                    installDirectCatalog(File(home), assets.open("codex-direct-models.json").use { it.readBytes() })
                    CodexRuntime.load(this) {
                        configure("HOME", home)
                        configure("CODEX_HOME", home)
                        configure("CODEX_EXEC_SERVER_URL", "none")
                        configure("RUST_MIN_STACK", stackBytes.toString())
                        configure("AIDE_MODEL_BASE_URL", baseUrl)
                        if(goals) configure("AIDE_THREAD_GOALS","1")
                        configure("TMPDIR", cacheDir.absolutePath)
                        configure("CODEX_CA_CERTIFICATE", writeTrustRoots().absolutePath)
                        if (key.isNotBlank()) configure("AIDE_MODEL_KEY", key)
                    }
                    val code = runServer(it.fd)
                    check(code == 0) { "原生引擎启动失败（$code）" }
                } catch (e: Exception) {
                    reportFailure(it, e.message ?: "引擎初始化失败")
                } catch (e: UnsatisfiedLinkError) {
                    reportFailure(it, "无法加载当前设备架构的 Codex 原生库")
                } finally {
                    Process.killProcess(Process.myPid())
                }
            }
        }, "aide-codex-server", stackBytes).start()
    }

    private fun reportFailure(peer: ParcelFileDescriptor, reason: String) {
        runCatching {
            val event = JSONObject().put("method", "aide/startFailed").put("params", JSONObject().put("reason", reason))
            FileOutputStream(peer.fileDescriptor).write((event.toString()+"\n").toByteArray())
        }
    }

    private fun writeTrustRoots(): File {
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trust.init(null as KeyStore?)
        val roots = trust.trustManagers.filterIsInstance<X509TrustManager>().flatMap { it.acceptedIssuers.toList() }
        check(roots.isNotEmpty())
        val pem = File(cacheDir, "codex-ca.pem")
        pem.bufferedWriter().use { out ->
            for (cert in roots) {
                out.appendLine("-----BEGIN CERTIFICATE-----")
                out.appendLine(Base64.encodeToString(cert.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n"))
                out.appendLine("-----END CERTIFICATE-----")
            }
        }
        return pem
    }

    override fun onUnbind(intent: Intent): Boolean {
        Process.killProcess(Process.myPid())
        return false
    }
}
