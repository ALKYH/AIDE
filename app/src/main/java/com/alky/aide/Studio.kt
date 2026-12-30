package com.alky.aide
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.*
class Studio:ComponentActivity(){
    override fun attachBaseContext(newBase:android.content.Context){
        super.attachBaseContext(AppLanguages.localized(newBase))
    }
    internal var chatLogoBounds: Rect? = null
    internal var chatLogoAlpha by mutableFloatStateOf(1f)
    internal var launchProgress by mutableFloatStateOf(1f)
    internal val promptQueues by lazy {ViewModelProvider(this)[PromptQueues::class.java]}
    internal val modelSession by lazy { ViewModelProvider(this)[ModelSession::class.java] }
    // Launcher labels are device-wide. A workspace change must not re-query every
    // installed activity while the new page is being composed.
    internal var launcherCache:List<SkyTarget>?=null
    internal var inForeground by mutableStateOf(false)
    internal var taskPage by mutableIntStateOf(-1)
    internal var flowTarget by mutableStateOf<Pair<String,String>?>(null)
    override fun onResume() { super.onResume(); inForeground=true; TaskAlerts.visibility(this,true) }
    override fun onStop() { TaskAlerts.visibility(this,false); super.onStop() }
    override fun onPause() { inForeground=false; launcherCache=null; super.onPause() }
    internal var sharedRepo by mutableStateOf<String?>(null)
    internal var sharedFiles by mutableStateOf<List<android.net.Uri>>(emptyList())
    internal var sharedText by mutableStateOf("")
    internal var quickFlow by mutableStateOf<String?>(null)
    internal var incomingScheme by mutableStateOf<String?>(null)
    private fun acceptShare(request:Intent) {
        if(request.action==quickFlowAction){
            quickFlow=request.getStringExtra("workflow")?.takeIf {it.length<=80}
            return
        }
        if(request.action==TaskAlerts.route){
            val project=request.getStringExtra("flowProject")
            val id=request.getStringExtra("flowThread")
            flowTarget=if(project!=null && id!=null && runCatching {
                (id=="first" || java.util.UUID.fromString(id).toString()==id) && (project=="default" ||
                    java.util.UUID.fromString(project).toString()==project) &&
                    FlowShelf(applicationContext,project).let { shelf ->
                        shelf.store.contains("item.$id") || shelf.chat.contains("thread.$id") ||
                            shelf.chat.getString("chatThread","first")==id && shelf.chat.contains("chat")
                    }
            }.getOrDefault(false))project to id else null
            taskPage=if(flowTarget!=null)-1 else if(request.getIntExtra("page",0)==2)2 else 0
            return
        }
        if(request.action==Intent.ACTION_VIEW){
            val uri=request.data ?: return
            if(uri.scheme=="aide" && uri.authority=="toolchain" && uri.path=="/import"){
                runCatching {
                    require(uri.toString().length<=100000){uiString(R.string.wb_uri_limit)}
                    ToolchainScheme.parse(requireNotNull(uri.getQueryParameter("spec")){uiString(R.string.wb_spec)}).json()
                }.onSuccess {incomingScheme=it}.onFailure {
                    android.widget.Toast.makeText(this,uiString(R.string.wb_invalid_uri)+it.localizedMessage,android.widget.Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if(request.action!=Intent.ACTION_SEND && request.action!=Intent.ACTION_SEND_MULTIPLE)return
        val text=try{
            val uris=sharedDocuments(request)
            if(uris.isNotEmpty()){
                val all=(sharedFiles+uris).distinct()
                require(all.size<=maxChatFiles){uiString(R.string.wb_share_limit)}
                sharedFiles=all
                return
            }
            request.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().take(16000)
        }catch(e:Exception){
            android.widget.Toast.makeText(this,uiString(R.string.wb_share_error),android.widget.Toast.LENGTH_LONG).show()
            return
        }
        sharedRepo=Regex("""https://github[.]com/([A-Za-z0-9-]+/[A-Za-z0-9_.-]+)""",RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.get(1)?.removeSuffix(".git")
        if(sharedRepo==null && text.isNotBlank())sharedText=text
    }
    override fun onSaveInstanceState(outState:Bundle){
        super.onSaveInstanceState(outState)
        outState.putParcelableArrayList("aide.share",ArrayList(sharedFiles))
        outState.putString("aide.text",sharedText)
        outState.putString("aide.quick",quickFlow)
        incomingScheme?.let {outState.putString("incomingScheme",it)}
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        acceptShare(intent)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val guide=getSharedPreferences("first-run",MODE_PRIVATE)
        if(!guide.contains("complete")){
            val existing=java.io.File(filesDir,"workspace").isDirectory || java.io.File(filesDir,"projects").isDirectory
            guide.edit().putBoolean("complete",existing).apply()
        }
        if (savedInstanceState == null && intent.action != Intent.ACTION_SEND) {
            val deadline=android.os.SystemClock.uptimeMillis()+1200L
            splash.setKeepOnScreenCondition {chatLogoBounds==null && android.os.SystemClock.uptimeMillis()<deadline}
            splash.setOnExitAnimationListener { screen ->
                screen.exitTo(chatLogoBounds) { logo, progress -> chatLogoAlpha=logo; launchProgress=progress }
            }
        }
        if(savedInstanceState==null)acceptShare(intent) else {
            incomingScheme=savedInstanceState.getString("incomingScheme")
            sharedFiles=savedInstanceState.getParcelableArrayList<android.net.Uri>("aide.share").orEmpty()
            sharedText=savedInstanceState.getString("aide.text").orEmpty()
            quickFlow=savedInstanceState.getString("aide.quick")
        }
        enableEdgeToEdge()
        val library=getSharedPreferences("projects",MODE_PRIVATE)
        setContent {
            val appearance by pref(getSharedPreferences("studio",MODE_PRIVATE),"theme","跟随系统")
            val dark=when(appearance){"深色"->true;"浅色"->false;else->isSystemInDarkTheme()}
            SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window,window.decorView).apply {
                    isAppearanceLightStatusBars=!dark;isAppearanceLightNavigationBars=!dark
                }
            }
            AideTheme(getSharedPreferences("studio",MODE_PRIVATE),dark){
                var active by remember {mutableStateOf(library.getString("active","default")!!)}
                val paths=WorkspaceStorage.prefs(this)
                val location by pref(paths,"root.$active","")
                val motion=remember {WorkspaceMotion()}
                RestoreFlowSchedules(getSharedPreferences("studio",MODE_PRIVATE))
                WorkflowTriggerHost()
                val switching=rememberCoroutineScope()
                // Retain just the last large transcript, not an Activity or a mounted page.
                val previousChat=remember {java.util.concurrent.atomic.AtomicReference<TranscriptSnapshot?>()}
                var handoff by remember {mutableStateOf<OpenProject?>(null)}
                var landing by rememberSaveable {mutableIntStateOf(0)}
                var settingsTarget by rememberSaveable {mutableStateOf("")}
                var retry by remember {mutableIntStateOf(0)}
                CompositionLocalProvider(LocalWorkspaceMotion provides motion){
                Box(Modifier.fillMaxSize()){
                key(active,location,retry) {
                    val initial=remember {handoff?.takeIf {it.workspace.projectId==active && it.workspace.root.path==location}}
                    val opening by produceState<Result<OpenProject>?>(initial?.let {Result.success(it)}){
                        if(initial==null)value=withContext(Dispatchers.IO){runCatching {openProject(this@Studio,active)}}
                        handoff=null
                    }
                    val result=opening
                    if(result==null){
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding()){
                            if(landing==0 && guide.getBoolean("complete",false)){
                                Box(Modifier.fillMaxWidth().height(ProjectBarHeight).padding(horizontal=4.dp),
                                    contentAlignment=androidx.compose.ui.Alignment.CenterStart){
                                    AideWordmark(Modifier.onGloballyPositioned {chatLogoBounds=it.boundsInWindow()}
                                        .graphicsLayer {alpha=chatLogoAlpha})
                                }
                            }
                            var slow by remember {mutableStateOf(false)}
                            LaunchedEffect(Unit){delay(240);slow=true}
                            if(slow)androidx.compose.material3.CircularProgressIndicator(Modifier.align(androidx.compose.ui.Alignment.Center))
                        }
                    } else if(result.isFailure){
                        SideEffect {chatLogoBounds=Rect.Zero}
                        var pick by remember {mutableStateOf(false)}
                        StorageRecovery(result.exceptionOrNull()?.localizedMessage.orEmpty(),paths.getString("mode.$active","")?.startsWith("/")==true,{retry++},{pick=true})
                        DialogWhen(pick){LibraryDialog(library,active,{pick=false}){pick=false;library.edit().putString("active",it).apply();active=it;retry++}}
                        } else {
                    val opened=result.getOrThrow()
                    val ws=opened.workspace
                    val switch:(WorkspaceDestination,()->Boolean)->Unit={ request,valid->
                        if(!motion.locked && active==request.origin)switching.launch {
                            try{
                                motion.switch(request,ws.isDeviceProject,load={
                                    withContext(Dispatchers.IO){
                                        val id=request.id ?: switchWorkspaceMode(applicationContext,library,request.device)
                                        openProject(this@Studio,id,previousChat.get())
                                    }
                                },title={library.getString("label.$it",uiString(R.string.wb_my_project)).orEmpty()},
                                    valid={active==request.origin && valid()}){next->
                                    val id=next.workspace.projectId
                                    previousChat.set(opened.timeline.snapshot())
                                    landing=request.toTab
                                    settingsTarget=request.settingsPage
                                    handoff=next
                                    library.edit().putString("active",id).apply()
                                    active=id
                                }
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){
                                android.widget.Toast.makeText(this@Studio,uiString(R.string.wb_switch_error)+e.localizedMessage,
                                    android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    LaunchedEffect(ws.projectId){
                        library.edit().putString(if(ws.isDeviceProject)"last.device" else "last.folder",ws.projectId).apply()
                        recordOpenedProject(applicationContext,library,ws.projectId)
                    }
                    val title=library.getString("label.$active",uiString(R.string.wb_my_project))!!
                    var firstRun by remember {mutableStateOf(!guide.getBoolean("complete",false))}
                    val guideGenerator=rememberSaveable(ws.projectId){mutableStateOf(false)}
                    ReviewHost(ws){
                    if(firstRun)FirstRunGuide(ws, guide, modelSession, Modifier.fillMaxSize(),
                        launch = { launchProgress }, logoModifier=Modifier
                        .onGloballyPositioned {chatLogoBounds=it.boundsInWindow()}.graphicsLayer {alpha=chatLogoAlpha}) {generate->
                        guideGenerator.value=generate
                        guide.edit().putBoolean("complete",true).remove("step").commit()
                        landing=0
                        chatLogoBounds=null
                        firstRun=false
                    } else Home(opened,title,landing,settingsTarget,switch,guideGenerator)
                    }
                    }
                }
                BlockWorkspaceInput(motion,Modifier.matchParentSize())
                }
                }
            }
        }
    }
    // Keep the transition's input lock in its own restart scope.
    @Composable private fun BlockWorkspaceInput(motion:WorkspaceMotion,modifier:Modifier){
        if(!motion.locked)return
        androidx.activity.compose.BackHandler {}
        Box(modifier.pointerInput(Unit){
            awaitPointerEventScope {while(true)awaitPointerEvent().changes.forEach {it.consume()}}
        })
    }

}

@Composable private fun RestoreFlowSchedules(settings:android.content.SharedPreferences){
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    val endpoint by pref(settings,"url","")
    val model by pref(settings,"model","")
    val chosen by pref(settings,"chatModel",if(endpoint.isBlank() || model.isBlank())offlineModel else model)
    LaunchedEffect(chosen,endpoint){
        withContext(Dispatchers.IO){runCatching {FlowAlarms.restore(context)}}
    }
}
