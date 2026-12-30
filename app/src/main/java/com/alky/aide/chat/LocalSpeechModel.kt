package com.alky.aide

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.vosk.Model
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection

internal enum class SpeechMode(val title:String) {
    Auto("自动"), Offline("仅本地"), System("系统服务")
}

internal object LocalSpeechModel {
    const val name="vosk-model-small-cn-0.22"
    const val url="https://alphacephei.com/vosk/models/$name.zip"
    private const val zipBytes=43_898_754L
    private const val modelBytes=68_292_271L
    private const val sha256="3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba"
    private fun root(ctx:Context)=File(ctx.noBackupFilesDir,"speech")
    private fun prefs(ctx:Context)=ctx.getSharedPreferences("speech",Context.MODE_PRIVATE)
    fun installed(ctx:Context)=hasModel(ctx) && VoskRuntime.installed(ctx)
    fun hasModel(ctx:Context)=File(root(ctx),"$name/.ready").isFile
    fun mode(ctx:Context)=SpeechMode.entries.firstOrNull {it.name==prefs(ctx).getString("mode",null)} ?: SpeechMode.Auto
    fun select(ctx:Context,choice:SpeechMode)=prefs(ctx).edit().putString("mode",choice.name).apply()

    // The transfer survives navigation. Publish only after verification and a native load test.
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var transfer:Job?=null
    var progress by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf("")
        private set
    var revision by mutableIntStateOf(0)
        private set

    fun cancel(){transfer?.cancel()}
    fun deploy(context:Context,source:Uri?=null)=manage(context,false,source)
    fun importEngine(context:Context,source:Uri)=manage(context,false,null,source)
    fun remove(context:Context)=manage(context,true,null)
    private fun manage(context:Context,remove:Boolean,source:Uri?,engine:Uri?=null){
        if(transfer?.isActive==true || progress!=null)return
        val ctx=context.applicationContext
        notice=""
        progress=if(remove)"正在移除…" else "准备部署…"
        transfer=scope.launch {
            try {
                withContext(Dispatchers.IO){
                    if(remove)lock.withLock {
                        release()
                        check(root(ctx).deleteRecursively()){"无法移除语音模型，请重试。"}
                    } else {
                        if(!VoskRuntime.installed(ctx) || engine!=null){
                            withContext(Dispatchers.Main){progress=ctx.getString(R.string.speech_runtime_installing)}
                        }
                        VoskRuntime.ensure(ctx,engine)
                        if(hasModel(ctx)){
                            // Upgrade from a bundled engine without redownloading the language model.
                            lock.withLock {
                                VoskRuntime.load(ctx)
                                Model(File(root(ctx),name).absolutePath).use {}
                            }
                        } else if(engine==null)install(ctx,source){progress=it}
                    }
                }
                notice=if(remove)"已移除模型" else ""
            }catch(_:CancellationException){notice="部署已取消"}
            catch(_:SecurityException){notice="无法读取文件，请重新选择模型 ZIP。"}
            catch(e:IllegalStateException){notice=e.message ?: "部署失败，请重试。"}
            catch(_:LinkageError){notice="当前设备无法加载本地语音引擎。"}
            catch(_:Exception){notice=if(source==null)"下载或部署失败，请检查网络和可用空间，也可从 ZIP 导入。"
                else "读取或部署失败，请检查模型文件和可用空间。"}
            finally {revision++;progress=null}
        }
    }

    private suspend fun install(ctx:Context,source:Uri?,report:suspend (String)->Unit){
        val base=root(ctx)
        val stage=File(base,"stage")
        val zip=File(base,"model.part")
        check(base.isDirectory || base.mkdirs()){"无法创建模型目录。"}
        check(!installed(ctx)){"语音模型已部署。"}
        stage.deleteRecursively()
        zip.delete()
        check(base.usableSpace>zipBytes+modelBytes+8_388_608){"请预留至少 120 MB 可用空间。"}
        try {
            val input=if(source!=null)ctx.contentResolver.openInputStream(source) ?: throw IOException()
                else ctx.offlineExtension("$name.zip")
            if(input!=null){
                input.use {copyVerified(it,zip,"导入",report)}
            }else{
                val connection=URL(url).openConnection() as HttpsURLConnection
                try {
                    connection.connectTimeout=12_000
                    connection.readTimeout=15_000
                    check(connection.responseCode==200){"下载失败（HTTP ${connection.responseCode}），可尝试导入 ZIP。"}
                    connection.inputStream.use {copyVerified(it,zip,"下载",report)}
                }finally {connection.disconnect()}
            }
            withContext(Dispatchers.Main){report("正在解压…")}
            var size=0L
            val buffer=ByteArray(65536)
            ZipInputStream(zip.inputStream().buffered()).use {input->
                while(true){
                    val entry=input.nextEntry ?: break
                    check(entry.name.startsWith("$name/"))
                    if(entry.isDirectory)continue
                    val out=File(stage,entry.name.removePrefix("$name/"))
                    check(out.canonicalPath.startsWith(stage.canonicalPath+File.separator))
                    out.parentFile!!.mkdirs()
                    out.outputStream().use {file->
                        while(true){
                            currentCoroutineContext().ensureActive()
                            val count=input.read(buffer)
                            if(count<0)break
                            size+=count
                            check(size<=modelBytes)
                            file.write(buffer,0,count)
                        }
                    }
                }
            }
            check(size==modelBytes){"模型不完整，请重新下载。"}
            withContext(Dispatchers.Main){report("正在验证识别引擎…")}
            VoskRuntime.load(ctx)
            Model(stage.absolutePath).use {}
            lock.withLock {
                currentCoroutineContext().ensureActive()
                val target=File(base,name)
                File(stage,".ready").writeText(sha256)
                check((!target.exists() || target.deleteRecursively()) && stage.renameTo(target)){"无法启用语音模型。"}
            }
        }finally {
            zip.delete()
            stage.deleteRecursively()
        }
    }

    private suspend fun copyVerified(input:InputStream,zip:File,label:String,report:suspend (String)->Unit){
        val digest=MessageDigest.getInstance("SHA-256")
        var total=0L
        var last=-1L
        val buffer=ByteArray(65536)
        val invalid="校验失败，请选择原版 $name.zip。"
        zip.outputStream().buffered().use {out->
            while(true){
                currentCoroutineContext().ensureActive()
                val count=input.read(buffer)
                if(count<0)break
                total+=count
                check(total<=zipBytes){invalid}
                digest.update(buffer,0,count)
                out.write(buffer,0,count)
                val percent=total*100/zipBytes
                if(percent!=last)withContext(Dispatchers.Main){
                    last=percent
                    report("正在$label · $percent%")
                }
            }
        }
        check(total==zipBytes && digest.digest().joinToString(""){"%02x".format(it)}==sha256){invalid}
    }

    // Avoid reloading the graph between successive dictations. Never close it under a recognizer.
    private val lock=Mutex()
    private var cached:Model?=null
    private var eviction:Job?=null
    private fun release(){cached?.close();cached=null}
    suspend fun <T> useModel(ctx:Context,run:suspend (Model)->T):T=lock.withLock {
        eviction?.cancel()
        check(installed(ctx)){"请先部署本地语音模型。"}
        VoskRuntime.load(ctx)
        val model=cached ?: Model(File(root(ctx),name).absolutePath).also {cached=it}
        try {run(model)}
        finally {
            eviction=scope.launch(Dispatchers.IO){
                delay(45_000)
                lock.withLock {release()}
            }
        }
    }
}
