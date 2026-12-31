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

    internal suspend fun liveFiles(): Boolean = withContext(Dispatchers.IO) {
        settings.getString("pythonEngine", "自动") != "MicroPython" && CPython.installedVersion(app) == CPython.version
    }

    suspend fun run(code: String, diagnostic: Boolean = false, dryRun: Boolean = false,
                    expected: PythonAction? = null, mount:PythonMount?=null, isolated:Boolean=false): String = withContext(Dispatchers.IO) {
        require(code.isNotBlank() && code.toByteArray().size <= 48 * 1024) { "脚本须在 48 KiB 以内" }
        pythonLock.withLock {
            check(!isolated || dryRun && mount==null){"隔离测试不得挂载工作区"}
            check(!diagnostic || code == pythonCheck) { "无效的自检脚本" }
            check(diagnostic || pythonAllowed(settings)) { "请先在设置中开启 Python 沙箱" }
            if (expected != null) {
                checkActionAllowed(callPythonTool)
                check(expected.enabled && expected in files.tools()) { "工具已更改或停用" }
            }
            val scopes = expected?.let { files.packageFor(it).permissions }
            check(mount==null || scopes==mount.permissions) { "工具权限声明已变化，请重新运行" }
            val native = CPython.selected(app, settings)
            check(native || JavaScriptSandbox.isSupported()) { "当前系统 WebView 不支持隔离引擎，请更新 WebView" }
            // Never merge a write-only tool's new files over an unread private snapshot.
            val restore = mount?.project!=true && !diagnostic && !dryRun &&
                (scopes==null || "file.read" in scopes) && settings.getString("pythonPersist", "开") == "开"
            val persist = restore && (scopes==null || "file.write" in scopes)
            val quota = choice("pythonQuota", 128, setOf(64,128,256)) * 1024
            val seconds = choice("pythonTimeout", 10, setOf(3,10,30))
            val script = if (native && diagnostic) """
                import os, sys, sqlite3, ssl, statistics, decimal, zlib
                from pathlib import Path
                Path('test').write_text('ok')
                assert Path('test').read_text() == 'ok'
                print(sys.version.split()[0], os.getcwd(), sqlite3.sqlite_version, ssl.OPENSSL_VERSION)
            """.trimIndent() else code
            val project=mount?.project==true
            val bridge=mount?.bridge
            check(bridge==null || native && liveFiles()){"Python 组件或设置已变化，请重新运行"}
            val seeds=if(restore)files.read() else JSONArray()
            if(native && mount!=null && bridge==null)require(mount.sources.values.sumOf {it.size}+mount.inputs.values.sumOf {it.size}<2*1024*1024){
                "CPython 当前文件传输上限约 2 MiB，请减少文件或切换轻量引擎"
            }
            val prefix=if(bridge==null)mount?.seed(seeds,native).orEmpty() else ""
            val program=if(!native || mount==null || bridge!=null)script else buildString {
                append(prefix)
                // Keep unchanged large inputs outside the legacy component's return frame.
                appendLine("def _aide_main():")
                appendLine("    import os")
                appendLine("    before = {}")
                if(project)for(path in mount.sources.keys){
                    val literal=JSONObject.quote("/work/"+path).replace("\\/","/")
                    appendLine("    with open($literal,'rb') as f: before[$literal]=f.read()")
                }
                appendLine("    exec(compile("+JSONObject.quote(script).replace("\\/","/")+",'<aide>','exec'), {'__name__':'__main__'})")
                appendLine("    for name, data in before.items():")
                appendLine("        with open(name,'rb') as f: same = data == f.read(len(data)+1)")
                appendLine("        if same: os.remove(name)")
                appendLine("_aide_main()")
            }
            val request = JSONObject().put("code", program)
                .put("files",seeds).put("project",project)
                .put("inputs",JSONArray(mount?.inputs?.keys?.toList().orEmpty()))
                .put("modules",if(diagnostic || isolated || scopes!=null && "file.read" !in scopes)JSONObject() else JSONObject(files.libraries()))
                .put("env", if (diagnostic || dryRun || scopes!=null && "file.read" !in scopes) JSONObject() else PythonFiles.parseEnvironment(files.environmentText()))
                .put("quota", if(project)PythonFiles.MAX_QUOTA else quota).put("persist", persist || project)
                .put("heap", choice("pythonHeap", 2, setOf(1,2,4)) * 1024 * 1024)
            bridge?.configure(request)
            val response = if (native) {
                val version=checkNotNull(CPython.installedVersion(app)){"CPython 组件已卸载"}
                val staged=version==CPython.version && (mount==null || bridge!=null)
                if(staged)request.put("code",CPython.bootstrap)
                val payload=request.toString().toByteArray()
                require(payload.size<=4*1024*1024){"CPython 组件输入帧超过 4 MiB，请减少挂载的文件或切换轻量引擎"}
                withTimeoutOrNull(300_000L){
                    CPython.run(app,payload,PythonExtensions(app).active(),bridge,seconds,version,
                        if(staged)program.toByteArray() else null){
                        check(diagnostic || pythonAllowed(settings)){"Python 执行权限已关闭"}
                        check(settings.getString("pythonEngine","自动")!="MicroPython"){"Python 引擎已切换，请重新运行"}
                        if(expected!=null)checkActionAllowed(callPythonTool)
                    }
                } ?: error("Python 会话超时，已关闭隔离进程")
            } else withTimeoutOrNull(seconds * 1000L) {
                JavaScriptSandbox.createConnectedInstanceAsync(app).result { it.close() }.use { sandbox ->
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
                        mount?.inputs?.values?.forEachIndexed {index,data->js.provideNamedData("input-$index",data)}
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
            val output = reply.getString("text").let {
                if(it.length<=14000)it else it.take(9000)+"\n…\n"+it.takeLast(4996)
            }
            val error = reply.getString("error")
            check(error.isEmpty()) { listOf(output.take(1900), error.takeLast(3000)).filter(String::isNotBlank).joinToString("\n") }
            if(mount!=null && project && bridge==null){
                val entries=PythonFiles.validated(reply.getJSONArray("files"),PythonFiles.MAX_QUOTA)
                val changes=linkedMapOf<String,ByteArray>()
                for(index in 0 until entries.length()){
                    val item=entries.getJSONObject(index)
                    if(!item.has("b"))continue
                    val name=item.getString("p")
                    val bytes=item.getString("b").hexToByteArray()
                    if(!bytes.contentEquals(mount.sources[name]))changes[name]=bytes
                }
                mount.outputs=changes
            }
            if (persist && settings.getString("pythonPersist","开") == "开") {
                val currentQuota = choice("pythonQuota", 128, setOf(64,128,256)) * 1024
                files.write(reply.getJSONArray("files"), minOf(quota, currentQuota))
            }
            output.trimEnd().ifEmpty { "Python 执行完成" }
        }
    }
}
