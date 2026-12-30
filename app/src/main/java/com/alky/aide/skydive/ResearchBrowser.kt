package com.alky.aide

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal object ResearchFiles {
    private val tag=Regex("""\n\n\[AIDE笔记 ([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})]$""")
    fun id(text:String)=if(text.startsWith("phone-use · "))tag.find(text)?.groupValues?.get(1) else null
    fun handoff(response:String):String {
        val content="phone-use · $response"
        return when {
            id(content)!=null->"助手 · $content"
            response.startsWith("已停止")->response
            else->"本轮已停止 · $response"
        }
    }
    fun display(text:String)=if(id(text)!=null)text.replace(tag,"") else text
    fun file(context:Context,id:String):File {
        require(UUID.fromString(id).toString()==id)
        return File(context.filesDir,"phone-notes/$id.html")
    }
    fun save(context:Context,note:ResearchNote):String {
        val id=UUID.randomUUID().toString()
        val dest=file(context,id)
        dest.parentFile!!.mkdirs()
        val tmp=File(dest.parentFile,"$id.part")
        try{
            tmp.writeText(note.html())
            check(tmp.length()>0 && tmp.renameTo(dest))
        }finally {tmp.delete()}
        return id
    }
    fun open(context:Context,id:String){
        context.startActivity(Intent(context,ResearchBrowser::class.java).putExtra("note",id))
    }
}

// The one-use rendezvous only carries a nonce through Android. Neither
// credentials nor model-provided URLs can launch the browser from an Intent.
internal class ResearchRun private constructor(private val context:Context,private val config:SkyLaunch,
    private val request:SkyRequest,private val inService:Boolean) {
    private val nonce=UUID.randomUUID().toString()
    val goal get()=request.task
    val screen=MutableStateFlow(ReaderScreen("打开资料浏览器"))
    val result=CompletableDeferred<String>()
    val ready=CompletableDeferred<Unit>()
    private val binding=checkNotNull(config.binding)
    private val prefs=context.getSharedPreferences("studio",0)
    private val policy=ToolReviewGate(prefs)
    private val started=SystemClock.elapsedRealtime()
    private lateinit var job:Job
    private fun guard(){
        if(!config.validFor(prefs) || binding!=SkyBinding.current(context) ||
            prefs.phoneAccess()!=phoneControl || request.handoff?.result?.isCancelled==true ||
            !policy.permitted(phoneTool,JSONObject().put("task",request.task)) ||
            !policy.deviceAllowed(SkyTool.Observe.wire,JSONObject()) || !policy.deviceAllowed(SkyTool.OpenApp.wire,JSONObject()))
            throw ResearchIssue("对话或手机操作权限已改变")
    }
    private val parent=request.handoff?.parent ?: binding.parent(context)
    private fun engine():TurnEngine=config.researchEngine(context,nonce,parent,request.handoff?.reportUsage)
    private fun timing(stage:String){
        if(context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0)
            Log.d("ReaderTiming","$stage ms=${SystemClock.elapsedRealtime()-started}")
    }
    private suspend fun collect():String {
        withTimeout(8000){ready.await()}
        timing("browser")
        val research=PhoneResearch(::engine,::guard,{frame->
            screen.value=frame
            request.handoff?.progress?.value=frame.stage
        },::timing)
        val note=withContext(Dispatchers.IO){research.run(request.task)}
        guard()
        val id=withContext(Dispatchers.IO){guard();ResearchFiles.save(context,note)}
        timing("saved")
        return "已整理 · ${note.sites.size} 个网站 · ${note.images} 张配图\n\n"+note.summary()+"\n\n[AIDE笔记 $id]"
    }
    private suspend fun execute(){
        val response=try {withTimeout(150000){collect()}}
            catch(_:TimeoutCancellationException){"资料收集超时，尚未完成笔记"}
            catch(_:CancellationException){"已停止资料收集"}
            catch(e:ResearchIssue){e.explanation}
            catch(e:Exception){
                timing("error-${e.javaClass.simpleName}")
                skyFailure(e,"无法完成资料收集，请检查模型或网络")
            }
        withContext(NonCancellable+Dispatchers.Main.immediate){
            try {
                if(!inService){
                    request.handoff?.result?.complete(ResearchFiles.handoff(response))
                }
            }finally {
                active.compareAndSet(this@ResearchRun,null)
                result.complete(response)
            }
        }
    }
    fun stop(){job.cancel()}
    companion object {
        private val active=AtomicReference<ResearchRun?>()
        fun find(nonce:String?)=active.get()?.takeIf {it.nonce==nonce}
        fun start(context:Context,config:SkyLaunch,request:SkyRequest,inService:Boolean=false):ResearchRun {
            check(inService || request.handoff!=null){"请通过手机操作工具发起资料任务"}
            val run=ResearchRun(context.applicationContext,config,request,inService)
            run.guard()
            check(active.compareAndSet(null,run)){"已有资料任务在运行"}
            try {
                context.startActivity(Intent(context,ResearchBrowser::class.java).putExtra("session",run.nonce)
                    .apply {if(context !is android.app.Activity)addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)})
                run.job=CoroutineScope(Dispatchers.Main.immediate).launch(start=CoroutineStart.UNDISPATCHED){run.execute()}
                val watcher=request.handoff?.result?.invokeOnCompletion {cause->if(cause is CancellationException)run.stop()}
                run.result.invokeOnCompletion {watcher?.dispose()}
                return run
            }catch(e:Exception){active.compareAndSet(run,null);throw e}
        }
    }
}

/** Read-only browser for public pages. Render only the clipped reader document,
 * with no navigation, account cookies, active content, forms or subrequests. */
class ResearchBrowser:ComponentActivity(){
    private var session:ResearchRun?=null
    override fun onDestroy(){
        if(!isChangingConfigurations)session?.stop()
        super.onDestroy()
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val run=ResearchRun.find(intent.getStringExtra("session"))
        session=run
        val note=intent.getStringExtra("note")?.let {ResearchFiles.file(this,it)}
        if(run==null && note==null){finish();return}
        val prefs=getSharedPreferences("studio",0)
        setContent {
            val theme by pref(prefs,"theme","跟随系统")
            val dark=when(theme){"深色"->true;"浅色"->false;else->isSystemInDarkTheme()}
            AideTheme(prefs,dark){
                var saved by remember {mutableStateOf(ReaderScreen(uiString(R.string.chat_note_reader)))}
                val frame=if(run!=null)run.screen.collectAsState().value else saved
                var exporting by remember {mutableStateOf(false)}
                val scope=rememberCoroutineScope()
                val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")){uri->
                    if(uri!=null && note!=null)scope.launch {
                        exporting=true
                        val ok=withContext(Dispatchers.IO){runCatching {
                            contentResolver.openOutputStream(uri,"wt")!!.use {out->note.inputStream().use {it.copyTo(out)}}
                        }.isSuccess}
                        exporting=false
                        android.widget.Toast.makeText(this@ResearchBrowser,if(ok)uiString(R.string.chat_note_exported) else uiString(R.string.chat_note_error),0).show()
                    }
                }
                LaunchedEffect(Unit){
                    if(run!=null){
                        run.ready.complete(Unit)
                        run.result.await()
                        finish()
                    }else if(note!=null){
                        val html=withContext(Dispatchers.IO){runCatching {note.readText()}.getOrDefault("")}
                        saved=ReaderScreen(if(html.isEmpty())uiString(R.string.chat_note_gone) else uiString(R.string.chat_note_reader),uiString(R.string.chat_note_offline),html)
                    }
                }
                fun close(){if(run==null)finish() else run.stop()}
                BackHandler {close()}
                Surface(Modifier.fillMaxSize()){
                    Column(Modifier.safeDrawingPadding()){
                        Row(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                            if(note!=null)WorkbenchButton(::close,emphasis=WorkbenchEmphasis.Quiet){Text(uiString(R.string.chat_back))}
                            Column(Modifier.weight(1f).padding(horizontal=6.dp)){
                                Text(chatLabel(frame.stage),style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                                Text(frame.host.ifEmpty {uiString(R.string.chat_note_public)},style=MaterialTheme.typography.labelMedium,
                                    color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                            if(run!=null)WorkbenchButton(::close,emphasis=WorkbenchEmphasis.Quiet){Text(uiString(R.string.chat_stop))}
                            else WorkbenchButton({export.launch(uiString(R.string.chat_note_filename))},enabled=!exporting && frame.html.isNotEmpty()){Text(uiString(R.string.chat_note_export))}
                        }
                        if(run!=null)androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                        if(run!=null && frame.html.isEmpty()){
                            Column(Modifier.fillMaxWidth().padding(24.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                                Text(uiString(R.string.chat_note_goal),style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                                Text(run.goal,style=MaterialTheme.typography.titleLarge,maxLines=7,overflow=TextOverflow.Ellipsis)
                                Text(uiString(R.string.chat_note_summary),style=MaterialTheme.typography.bodyMedium,
                                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }else AndroidView(factory={ctx->WebView(ctx).apply {
                            settings.apply {
                                javaScriptEnabled=false
                                allowContentAccess=false
                                allowFileAccess=false
                                blockNetworkLoads=true
                                cacheMode=WebSettings.LOAD_NO_CACHE
                                setSupportMultipleWindows(false)
                                setGeolocationEnabled(false)
                            }
                            setBackgroundColor(if(dark)0xff101513.toInt() else 0xfff3f6f5.toInt())
                            webViewClient=object:WebViewClient(){
                                override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean {
                                    if(note!=null && request.hasGesture() && request.isForMainFrame &&
                                        ResearchWeb.url(request.url.toString())!=null)
                                        runCatching {startActivity(Intent(Intent.ACTION_VIEW,request.url).addCategory(Intent.CATEGORY_BROWSABLE))}
                                    return true
                                }
                            }
                        }},modifier=Modifier.fillMaxWidth().weight(1f),onRelease={it.destroy()}){web->
                            if(frame.html.isNotEmpty() && web.tag!==frame.html){
                                web.tag=frame.html
                                web.loadDataWithBaseURL("https://reader.invalid/",frame.html,"text/html","UTF-8",null)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun SkyLaunch.researchEngine(context:Context,nonce:String,parent:PhoneParent?,usage:((ContextUsage)->Unit)?):TurnEngine {
    val worker=when(engine){
        ModelEngine.Native->Agent(skyServiceUrl(engine,endpoint.trimEnd('/').removeSuffix("/realtime")),chatModel,key,phoneLowEffort=lowEffort)
            .also {it.reportUsage=usage}
        ModelEngine.Codex->CodexAgent(context,endpoint,chatModel,key).apply {
            phoneWorker=true
            configure(CodexSession(projectKey=chatDigest("research-$nonce"),effort=if(lowEffort)"low" else null,
                onUsage={usage?.invoke(it.copy(counter=null))}))
        }
    }
    return object:TurnEngine by worker {
        override suspend fun next(history:org.json.JSONArray,allowed:Set<String>,onText:((String)->Unit)?)=
            worker.next(parent?.scope(history) ?: history,allowed,onText)
    }
}
