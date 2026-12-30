package com.alky.aide

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

// Only the APK-managed Bash process is executed. Never add archive binaries or project
// directories to PATH. Toolchain builds still use the separate full Termux installation.
internal data class TermuxPack(
    val tag:String, val version:String, val archive:RuntimeFile, val bash:RuntimeFile,
    val libraries:Map<String,RuntimeFile>
){
    val urls:List<String> get(){
        val origin="https://github.com/termux/termux-packages/releases/download/"+tag.replace("+","%2B")+"/"+archive.name
        return listOf(origin,"https://gh-proxy.com/$origin")
    }
    fun installed(folder:File)=libraries.values.all {
        val file=File(folder,it.name)
        file.isFile && file.length()==it.size
    }
    fun verified(folder:File)=libraries.values.all {
        val file=File(folder,it.name)
        !Files.isSymbolicLink(file.toPath()) && it.matches(file)
    }

    fun extract(zip:File,stage:File){
        require(archive.matches(zip)){"请使用原版 "+archive.name+"，大小或 SHA-256 不匹配"}
        ZipFile(zip).use {reader->
            libraries.forEach {(name,lib)->
                val entry=reader.getEntry("lib/$name") ?: error("缺少 $name")
                require(!entry.isDirectory && entry.size==lib.size){"库文件大小不匹配"}
                val file=File(stage,lib.name)
                check(file.createNewFile()){"无法创建库文件"}
                reader.getInputStream(entry).use {input->
                    file.outputStream().buffered().use {out->input.copyTo(out,65536)}
                }
                check(lib.matches(file) && file.setReadOnly()){"无法验证或锁定 "+lib.name}
            }
        }
    }
    companion object {
        private val dependencies=mapOf(
            "libreadline.so.8.3" to "libreadline.so.8",
            "libandroid-support.so" to "libandroid-support.so",
            "libiconv.so" to "libiconv.so",
            "libncursesw.so.6.5" to "libncursesw.so.6"
        )
        fun read(catalog:JSONObject,abi:String):TermuxPack?{
            val spec=catalog.getJSONObject("packs").optJSONObject(abi) ?: return null
            val libs=spec.getJSONObject("libraries")
            require(libs.keys().asSequence().toSet()==dependencies.keys)
            fun file(name:String,item:JSONObject)=RuntimeFile(name,item.getLong("size"),item.getString("sha256"))
            return TermuxPack(catalog.getString("tag"),catalog.getString("version"),
                file(spec.getString("asset"),spec),file("libaidebash.so",spec.getJSONObject("bash")),
                dependencies.mapValues {(name,soname)->file(soname,libs.getJSONObject(name))})
        }
    }
}

internal object TermuxRuntime {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val lock=Mutex()
    private var pending:Deferred<Unit>?=null
    private val activity=MutableStateFlow<ToolActivity?>(null)
    val status=activity.asStateFlow()
    private val running=MutableStateFlow<String?>(null)
    val execution=running.asStateFlow()
    @Volatile private var catalog:JSONObject?=null

    fun pack(context:Context):TermuxPack?{
        val data=catalog ?: context.assets.open("termux-bash.json").bufferedReader().use {
            JSONObject(it.readText()).also {catalog=it}
        }
        val abi=when(File(context.applicationInfo.nativeLibraryDir).name){
            "arm64" -> "arm64-v8a"
            "x86_64" -> "x86_64"
            else -> return null
        }
        return TermuxPack.read(data,abi)
    }
    private fun binary(context:Context)=File(context.applicationInfo.nativeLibraryDir,"libaidebash.so")
    private fun root(context:Context)=File(context.noBackupFilesDir,"termux-runtime")
    private fun libs(context:Context,pack:TermuxPack)=File(root(context),pack.archive.hash)
    fun supported(context:Context)=pack(context)!=null && binary(context).canExecute()
    fun installed(context:Context)=supported(context) && pack(context)?.let {it.installed(libs(context,it))}==true

    @Synchronized fun prepare(context:Context,source:Uri?=null):Deferred<Unit>{
        pending?.takeUnless {it.isCompleted}?.let {return it}
        val app=context.applicationContext
        return scope.async {
            try{
                val pack=pack(app) ?: error("当前架构不支持内置 Termux Bash")
                check(binary(app).canExecute() && pack.bash.matches(binary(app))){"Bash 入口校验失败，请重新安装 AIDE"}
                lock.withLock {
                    if(!pack.verified(libs(app,pack)))deploy(app,pack,source)
                }
                activity.value=ToolActivity("内置 Bash 已就绪")
            }catch(e:CancellationException){activity.value=ToolActivity("已取消部署");throw e}
            catch(e:Exception){activity.value=ToolActivity(e.message ?: "部署失败");throw e}
        }.also {pending=it}
    }
    @Synchronized fun cancel(){pending?.cancel()}
    fun remove(context:Context):Job{
        val app=context.applicationContext
        return scope.launch {
            lock.withLock {
                runCatching {
                    val pack=pack(app) ?: return@launch
                    clearFolder(libs(app,pack))
                }.onSuccess {activity.value=ToolActivity("已清理运行库")}
                    .onFailure {activity.value=ToolActivity("清理失败，请重试")}
            }
        }
    }
    private fun clearFolder(folder:File){
        if(!Files.isSymbolicLink(folder.toPath()))folder.listFiles()?.forEach {Files.deleteIfExists(it.toPath())}
        Files.deleteIfExists(folder.toPath())
    }
    private suspend fun deploy(context:Context,pack:TermuxPack,source:Uri?){
        val base=root(context)
        check(base.isDirectory || base.mkdirs()){"无法创建 Bash 运行目录"}
        val target=libs(context,pack)
        val stage=File(base,"installing")
        val zip=File(base,"download.zip")
        val spec=pack.archive
        val job=currentCoroutineContext()
        try {
            clearFolder(stage)
            Files.deleteIfExists(zip.toPath())
            check(stage.mkdir() && base.usableSpace>spec.size+6_291_456){"请预留至少 40 MB 本机存储"}
            check(zip.createNewFile())
            if(source!=null){
                activity.value=ToolActivity("正在导入",total=spec.size,busy=true)
                val input=context.contentResolver.openInputStream(source) ?: error("无法打开 ZIP")
                input.use {
                    zip.outputStream().buffered().use {out->
                        val buffer=ByteArray(65536)
                        var size=0L
                        while(true){
                            job.ensureActive()
                            val n=input.read(buffer)
                            if(n<0)break
                            size+=n
                            require(size<=spec.size){"请选择原版 "+spec.name}
                            out.write(buffer,0,n)
                        }
                    }
                }
            }else{
                var last:Exception?=null
                for(url in pack.urls){
                    job.ensureActive()
                    val label="下载运行库 · "+URL(url).host
                    activity.value=ToolActivity(label,total=spec.size,busy=true)
                    try{
                        zip.outputStream().buffered().use {out->
                            ToolDownloads.download(url,spec.hash,spec.size,out){received,total->
                                job.ensureActive()
                                activity.value=ToolActivity(label,received,total,true)
                            }
                        }
                        last=null
                        break
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){last=e}
                }
                last?.let {throw IOException("下载失败，可导入 "+spec.name+" · "+it.message,it)}
            }
            job.ensureActive()
            activity.value=ToolActivity("校验运行库与 Bash 启动测试",busy=true)
            pack.extract(zip,stage)
            val probe=run(context,context.cacheDir,stage,"printf '%s' \"\$BASH_VERSION\"",10_000)
            check(probe.first==0 && probe.second.startsWith(pack.version)){
                "Bash 启动失败 · "+probe.second.take(220)
            }
            job.ensureActive()
            clearFolder(target)
            check(stage.renameTo(target)){"无法启用运行库"}
        }finally {zip.delete();clearFolder(stage)}
    }

    suspend fun execute(ws:Workspace,command:String):String=withContext(Dispatchers.IO){
        require(command.isNotBlank() && '\u0000' !in command && command.length<=16384){"命令为空或过长"}
        val ctx=ws.context.applicationContext
        prepare(ctx).await()
        lock.withLock {
            val pack=pack(ctx) ?: error("当前架构不支持内置 Termux Bash")
            val folder=libs(ctx,pack)
            check(pack.verified(folder)){"Bash 运行库缺失或已变化，请重新部署"}
            running.value="正在启动 Bash…"
            try {
                val (code,text)=run(ctx,ws.root,folder,command,90_000,supervise=true)
                "退出码 $code"+if(text.isEmpty())"" else "\n$text"
            }finally {running.value=null}
        }
    }
    // Use an independent process group for the user's command. A cancelled wait or normal
    // exit closes that group, including pipes and background children. $1 is a single argv
    // value, never interpolated into this trusted supervisor's source.
    private val supervisor="""
        worker=
        cleanup(){
            if [[ -n "${'$'}worker" ]]; then
                kill -KILL -- "-${'$'}worker" 2>/dev/null || :
            fi
        }
        trap cleanup EXIT
        trap 'exit 130' HUP INT TERM
        if [[ -x /system/bin/setsid ]]; then
            /system/bin/setsid "${'$'}SHELL" --noprofile --norc -c "${'$'}1" bash </dev/null &
        else
            set -m
            "${'$'}SHELL" --noprofile --norc -c "${'$'}1" bash </dev/null &
        fi
        worker=${'$'}!
        wait "${'$'}worker"
        exit "${'$'}?"
    """.trimIndent()

    private suspend fun run(ctx:Context,cwd:File,folder:File,command:String,timeout:Long,
                            supervise:Boolean=false):Pair<Int,String>{
        val bash=binary(ctx).absolutePath
        val home=File(root(ctx),"home").apply {mkdirs()}
        val arguments=mutableListOf(bash,"--noprofile","--norc","-c")
        if(supervise)arguments.addAll(listOf(supervisor,"bash",command))
        else arguments.addAll(listOf(command,"bash"))
        val builder=ProcessBuilder(arguments).directory(cwd).redirectErrorStream(true)
        builder.environment().apply {
            clear()
            put("HOME",home.absolutePath)
            put("LD_LIBRARY_PATH",folder.absolutePath)
            put("SHELL",bash)
            put("PATH","/system/bin")
            put("TMPDIR",ctx.cacheDir.absolutePath)
            put("LANG","C.UTF-8")
            put("ANDROID_ROOT","/system")
            put("ANDROID_DATA","/data")
        }
        currentCoroutineContext().ensureActive()
        val process=builder.start()
        try{
            process.outputStream.close()
            val output=ByteArrayOutputStream()
            val bytes=ByteArray(8192)
            val start=SystemClock.elapsedRealtime()
            val limit=65536
            var truncated=false
            process.inputStream.use {input->
                while(true){
                    currentCoroutineContext().ensureActive()
                    val elapsed=SystemClock.elapsedRealtime()-start
                    check(elapsed<timeout){"命令执行超时"}
                    if(supervise)running.value="Bash 执行中 · "+(elapsed/1000)+" 秒"
                    val available=input.available()
                    if(available>0){
                        val n=input.read(bytes,0,minOf(available,bytes.size))
                        if(n<0)break
                        val keep=minOf(n,limit-output.size())
                        output.write(bytes,0,keep)
                        if(keep<n)truncated=true
                    }else if(process.waitFor(40,TimeUnit.MILLISECONDS) && input.available()==0)break
                }
            }
            return process.exitValue() to (output.toString("UTF-8").trimEnd()+if(truncated)"\n… 输出已截断" else "")
        }finally {
            if(process.isAlive){
                process.destroy()
                if(!process.waitFor(800,TimeUnit.MILLISECONDS))process.destroyForcibly()
            }
        }
    }
}
