package com.alky.aide

import android.content.Context
import android.content.SharedPreferences
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptSandbox
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import kotlin.coroutines.resumeWithException

internal const val pythonGroup = "Python 沙箱"
internal const val pythonTool = "run_python"
internal const val pythonCheck = "import os, sys\nfrom ulab import numpy as np\nprint(sys.version)\nprint(os.getcwd(), int(np.sum(np.array([1, 2, 3]))))"

internal fun pythonAllowed(settings: SharedPreferences): Boolean =
    pythonGroup in settings.getString("toolGroups", toolGroups.keys.joinToString(",")).orEmpty().split(',') &&
        pythonTool !in settings.getString("agentDeniedTools", "").orEmpty().split(',')

private val pythonLock = Mutex()

// Reuse immutable bootstrap data only. Every evaluation still owns a new
// isolate, heap, entropy source and in-memory filesystem.
private class PythonBootstrap(ctx:Context){
    val binary=ctx.assets.open("python/micropython-ulab.wasm").use {it.readBytes()}
    val script=listOf("micropython.js","runner.js").joinToString("\n"){name->
        ctx.assets.open("python/$name").bufferedReader().use {it.readText()}
    }
}
private var bootstrap:java.lang.ref.SoftReference<PythonBootstrap>?=null
private val direct = Executor { it.run() }
private val random = SecureRandom()

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private suspend fun <T> ListenableFuture<T>.result(onLost: (T) -> Unit = {}): T =
    suspendCancellableCoroutine { continuation ->
        addListener({
            try {
                continuation.resume(get()) { _, value, _ -> onLost(value) }
            } catch (e: ExecutionException) {
                continuation.resumeWithException(e.cause ?: e)
            } catch (e: Exception) {
                continuation.resumeWithException(e)
            }
        }, direct)
    }

// Even the bridge result is guest-controlled. Read only a flat, bounded schema.
private fun decodePythonResult(value:String):JSONObject {
    val result=JSONObject()
    android.util.JsonReader(value.reader()).use { reader->
        reader.beginObject()
        while(reader.hasNext()){
            val key=reader.nextName()
            require(!result.has(key))
            when(key){
                "text","error" -> result.put(key,reader.nextString())
                "files" -> {
                    val entries=JSONArray()
                    reader.beginArray()
                    while(reader.hasNext()){
                        require(entries.length()<128){"虚拟目录超过 128 项"}
                        val entry=JSONObject()
                        reader.beginObject()
                        while(reader.hasNext()){
                            val field=reader.nextName()
                            require(field in setOf("p","b") && !entry.has(field))
                            entry.put(field,reader.nextString())
                        }
                        reader.endObject()
                        entries.put(entry)
                    }
                    reader.endArray()
                    result.put(key,entries)
                }
                else -> error("无效的沙箱回执")
            }
        }
        reader.endObject()
        require(reader.peek()==android.util.JsonToken.END_DOCUMENT)
    }
    return result
}

internal class AgentPython(context: Context, project: String) {
    private val app = context.applicationContext
    private val settings = app.getSharedPreferences("studio", Context.MODE_PRIVATE)
    private val files = PythonFiles(File(app.noBackupFilesDir, "agent-python"), project)
    private fun choice(key: String, fallback: Int, choices: Set<Int>) =
        settings.getString(key, fallback.toString())?.toIntOrNull()?.takeIf { it in choices } ?: fallback

    suspend fun <T> storage(action: (PythonFiles) -> T): T = withContext(Dispatchers.IO) {
        pythonLock.withLock { action(files) }
    }

    suspend fun installDataTools()=storage {store->
        val installed=PythonModules.names(store.libraries())
        val names=listOf("csv.py","statistics.py").filter {it.removeSuffix(".py") !in installed}
        if(names.isEmpty())return@storage "数据工具已安装"
        val data=names.associateWith {name->
            app.assets.open("python/extras/$name").bufferedReader().use {it.readText()}
        }
        store.install(data)
        "已安装 "+PythonModules.names(data).joinToString()
    }

    internal fun checkActionAllowed(id: String) {
        check(pythonAllowed(settings) && id !in settings.getString("agentDeniedTools", "").orEmpty().split(',')) {
            "Python 工具权限已关闭"
        }
    }

    suspend fun run(code: String, diagnostic: Boolean = false, dryRun: Boolean = false,
                    expected: PythonAction? = null): String = withContext(Dispatchers.IO) {
        require(code.isNotBlank() && code.toByteArray().size <= 48 * 1024) { "脚本须在 48 KiB 以内" }
        pythonLock.withLock {
            check(!diagnostic || code == pythonCheck) { "无效的自检脚本" }
            check(diagnostic || pythonAllowed(settings)) { "请先在设置中开启 Python 沙箱" }
            if (expected != null) {
                checkActionAllowed(callPythonTool)
                check(expected.enabled && expected in files.tools()) { "工具已更改或停用" }
            }
            val native = CPython.selected(app, settings)
            check(native || JavaScriptSandbox.isSupported()) { "当前系统 WebView 不支持隔离引擎，请更新 WebView" }
            val persist = !diagnostic && !dryRun && settings.getString("pythonPersist", "开") == "开"
            val quota = choice("pythonQuota", 128, setOf(64,128,256)) * 1024
            val seconds = choice("pythonTimeout", 10, setOf(3,10,30))
            val script = if (native && diagnostic) """
                import os, sys, sqlite3, ssl, statistics, decimal, zlib
                from pathlib import Path
                Path('test').write_text('ok')
                assert Path('test').read_text() == 'ok'
                print(sys.version.split()[0], os.getcwd(), sqlite3.sqlite_version, ssl.OPENSSL_VERSION)
            """.trimIndent() else code
            val request = JSONObject().put("code", script)
                .put("files", if (persist) files.read() else JSONArray())
                .put("modules",if(diagnostic)JSONObject() else JSONObject(files.libraries()))
                .put("env", if (diagnostic || dryRun) JSONObject() else PythonFiles.parseEnvironment(files.environmentText()))
                .put("quota", quota).put("persist", persist)
                .put("heap", choice("pythonHeap", 2, setOf(1,2,4)) * 1024 * 1024)
            val response = withTimeoutOrNull(seconds * 1000L) {
                if (native) CPython.run(app, request.toString().toByteArray(), PythonExtensions(app).active())
                else JavaScriptSandbox.createConnectedInstanceAsync(app).result { it.close() }.use { sandbox ->
                    val features = listOf(JavaScriptSandbox.JS_FEATURE_WASM_COMPILATION,
                        JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN, JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE,
                        JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER,
                        JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)
                    check(features.all(sandbox::isFeatureSupported)) { "请更新系统 WebView 以支持受限的 WebAssembly 沙箱" }
                    val limits = IsolateStartupParameters().apply {
                        maxHeapSizeBytes = 32L * 1024 * 1024
                        maxEvaluationReturnSizeBytes = PythonFiles.MAX_RECORD + 96 * 1024
                    }
                    sandbox.createIsolate(limits).use { js ->
                        js.provideNamedData("request", request.toString().toByteArray())
                        js.provideNamedData("entropy", ByteArray(4096).also(random::nextBytes))
                        val runtime=bootstrap?.get() ?: PythonBootstrap(app).also {
                            bootstrap=java.lang.ref.SoftReference(it)
                        }
                        js.provideNamedData("interpreter",runtime.binary)
                        js.evaluateJavaScriptAsync(runtime.script).result()
                    }
                }
            } ?: error("Python 执行超时（${seconds} 秒），进程已关闭")
            currentCoroutineContext().ensureActive()
            check(diagnostic || pythonAllowed(settings)) { "Python 执行权限已关闭" }
            val reply = decodePythonResult(response)
            val output = reply.getString("text").take(14000)
            val error = reply.getString("error")
            check(error.isEmpty()) { listOf(output, error.take(3000)).filter(String::isNotBlank).joinToString("\n") }
            if (persist && settings.getString("pythonPersist","开") == "开") {
                val currentQuota = choice("pythonQuota", 128, setOf(64,128,256)) * 1024
                files.write(reply.getJSONArray("files"), minOf(quota, currentQuota))
            }
            output.trimEnd().ifEmpty { "Python 执行完成" }
        }
    }
}
