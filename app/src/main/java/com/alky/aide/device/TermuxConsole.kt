package com.alky.aide

import android.content.SharedPreferences
import android.content.Context
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import kotlinx.coroutines.Job
import org.json.JSONObject
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val consoleLimit=12_000

internal fun finishTerminalCommand(prefs:SharedPreferences,id:String,result:Bundle?){
    if(TermuxPackages.finish(id,result))return
    val output=listOf("stdout","stderr","errmsg").mapNotNull {result?.getString(it)?.trimEnd()?.takeIf(String::isNotEmpty)}
        .joinToString("\n").takeLast(consoleLimit)
    val exit=result?.takeIf {it.containsKey("exitCode")}?.getInt("exitCode")
    val status=if(exit==null)"未收到退出码" else "退出码 $exit"
    synchronized(prefs){
        if(prefs.getString("terminalPending",null)==id)prefs.edit().remove("terminalPending")
            .putString("terminalOutput",listOf(status,output).filter(String::isNotBlank).joinToString("\n")).apply()
    }
}

private fun Workspace.runTerminalCommand(command:String){
    val id=UUID.randomUUID().toString()
    synchronized(preferences){
        check(preferences.getString("terminalPending",null)==null){"上一条命令仍在执行"}
        preferences.edit().putString("terminalPending",id).remove("terminalOutput").apply()
    }
    try{
        dispatchTermux(id,command,false,"Termux 命令",callbackHost="terminal")
    }catch(e:Exception){
        finishTerminalCommand(preferences,id,Bundle().apply {putString("errmsg",e.localizedMessage ?: "命令提交失败")})
    }
}

internal data class TerminalSource(val title:String,val status:String="",val job:String="",val running:Boolean=false,
    val chat:ChatTimeline?=null,val callId:String?=null,val phase:String="",val logFile:(()->File?)?=null)

internal val LocalReviewGate=staticCompositionLocalOf<ToolReviewGate?> {null}

private val LocalTerminal=staticCompositionLocalOf<MutableState<State<TerminalSource>?>?> {null}

internal val LocalHeaderTerminals=compositionLocalOf<androidx.compose.runtime.snapshots.SnapshotStateList<State<TerminalSource>>?> {null}

@Composable internal fun TerminalAction(source:TerminalSource){
    val registry=LocalHeaderTerminals.current
    if(registry!=null){
        val active=LocalPanelActive.current
        val current=rememberUpdatedState(source)
        DisposableEffect(registry,current,active){
            if(active)registry.add(current)
            onDispose {registry.remove(current)}
        }
    }else HeaderTerminalButton(source)
}

@Composable internal fun HeaderTerminalButton(source:TerminalSource,beforeOpen:()->Unit={}){
    val host=LocalTerminal.current ?: return
    val current=rememberUpdatedState(source)
    DisposableEffect(host,current){onDispose {if(host.value===current)host.value=null}}
    val colors=MiuixTheme.colorScheme
    Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){
        Box(Modifier.size(35.dp).background(colors.primary.copy(alpha=.09f),RoundedCornerShape(13.dp)))
        WorkbenchIcon("term","工具详情与终端",true){beforeOpen();host.value=current}
        if(source.running || source.phase.isNotBlank())Box(Modifier.align(Alignment.TopEnd).padding(6.dp)
            .size(9.dp).background(colors.primary,CircleShape).border(1.dp,colors.surface,CircleShape))
    }
}

@Composable internal fun TerminalHost(ws:Workspace,content:@Composable ()->Unit){
    val selected=remember(ws){mutableStateOf<State<TerminalSource>?>(null)}
    val gate=remember(ws){ToolReviewGate(ws.context.getSharedPreferences("studio",Context.MODE_PRIVATE))}
    CompositionLocalProvider(LocalTerminal provides selected,LocalReviewGate provides gate){
        val visibility=remember(ws){MutableTransitionState(false)}
        val source=selected.value
        var last by remember(ws){mutableStateOf<State<TerminalSource>?>(null)}
        visibility.targetState=source!=null
        SideEffect {
            if(source!=null)last=source else if(visibility.isIdle && !visibility.currentState)last=null
        }
        // Read transition state during composition so a settled exit releases the log reader and draft.
        val displayed=source ?: last.takeUnless {visibility.isIdle && !visibility.currentState}
        Box(Modifier.fillMaxSize()){
            content()
            displayed?.let {TerminalWindow(ws,it.value,visibility){selected.value=null}}
            ToolReviewDialog(gate)
        }
    }
}

@Composable private fun TerminalWindow(ws:Workspace,source:TerminalSource,visibility:MutableTransitionState<Boolean>,close:()->Unit){
    val colors=MiuixTheme.colorScheme
    val keyboard=LocalSoftwareKeyboardController.current
    var focused by remember {mutableStateOf(false)}
    fun dismiss(){if(focused)keyboard?.hide();close()}
    BackHandler(enabled=visibility.targetState){dismiss()}
    var input by rememberSaveable(ws.projectId){mutableStateOf("")}
    var results by remember {mutableStateOf(true)}
    val record=source.callId?.let {id->source.chat?.let {toolRecord(it,id)}}
    val running=if(record!=null)record.optString("state")=="running" else source.running
    val name=record?.optString("name").orEmpty()
    val heading=reviewTool(name)?.title ?: source.title
    var x by rememberSaveable {mutableFloatStateOf(.5f)}
    var y by rememberSaveable {mutableFloatStateOf(.54f)}
    val density=LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime)).padding(6.dp)){
        val width=minOf(maxWidth*.94f,500.dp)
        val height=minOf(maxHeight,if(maxHeight<320.dp)maxHeight else minOf(462.dp,maxHeight*.62f))
        val dx=with(density){(maxWidth-width).toPx()};val dy=with(density){(maxHeight-height).toPx()}
        val shape=RoundedCornerShape(28.dp)
        AnimatedVisibility(visibleState=visibility,modifier=Modifier.offset {IntOffset((x*dx).roundToInt(),(y*dy).roundToInt())},
            enter=fadeIn(panelSpring())+scaleIn(panelSpring(),initialScale=.94f),
            exit=fadeOut(panelDismiss())+scaleOut(panelDismiss(),targetScale=.94f)){
        Column(Modifier.size(width,height).then(if(visibility.targetState)Modifier else Modifier.blockExitingPanel())
            .shadow(14.dp,shape).clip(shape).background(colors.surface)
            .border(1.dp,colors.onSurface.copy(alpha=.075f),shape)
            .pointerInput(Unit){awaitPointerEventScope {while(true)awaitPointerEvent()}}
            .semantics {paneTitle="工具详情与终端"}){
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top=9.dp).size(32.dp,4.dp).background(colors.onSurface.copy(alpha=.18f),CircleShape))
            Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.weight(1f).heightIn(min=48.dp).semantics {contentDescription="拖动工具浮窗"}
                    .pointerInput(dx,dy){detectDragGestures {change,delta->
                        change.consume()
                        if(dx>0)x=(x+delta.x/dx).coerceIn(0f,1f)
                        if(dy>0)y=(y+delta.y/dy).coerceIn(0f,1f)
                    }}.padding(start=8.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Glyph("term",19,tint=colors.primary)
                    Text(if(results)heading else "终端",style=MiuixTheme.textStyles.subtitle,color=colors.onSurface,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(results)Text(when(record?.optString("state")){
                    "ok"->"已完成";"failed"->"失败";"stopped"->"已停止"
                    else->if(running)"执行中" else "就绪"
                },color=if(running)colors.primary else colors.onSurfaceVariantSummary,
                    style=androidx.compose.material3.MaterialTheme.typography.labelMedium)
                WorkbenchIcon("close","关闭工具浮窗",true){dismiss()}
            }
            if(height>260.dp)Row(Modifier.fillMaxWidth().padding(horizontal=14.dp).padding(bottom=8.dp),
                horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf(true,false).forEach {details->
                    WorkbenchButton({results=details;if(details && focused)keyboard?.hide()},
                        modifier=Modifier.weight(1f).semantics {selected=results==details},
                        emphasis=if(details==results)WorkbenchEmphasis.Secondary else WorkbenchEmphasis.Quiet){
                        Text(if(details)"工具详情" else "终端命令",
                            color=if(details==results)colors.primary else colors.onSurfaceVariantSummary)
                    }
                }
            }
            PanelSwap(results,Modifier.fillMaxWidth().weight(1f),direction={_,to->if(to)1 else -1}){output->
                if(output && source.chat!=null && source.callId!=null && record!=null){
                    val body=toolOutput(source.chat,source.callId,record)
                    key(source.callId){
                        Column(Modifier.fillMaxSize().padding(horizontal=14.dp).padding(bottom=14.dp)){
                            val began=record.optLong("start")
                            var now by remember {mutableLongStateOf(System.currentTimeMillis())}
                            LaunchedEffect(running){while(running){now=System.currentTimeMillis();delay(1000)}}
                            val elapsed=(record.optLong("end",now)-began).coerceAtLeast(0)/1000
                            Text(name+(if(began>0)"  ·  "+elapsed+" 秒" else ""),
                                style=androidx.compose.material3.MaterialTheme.typography.labelMedium,
                                color=colors.onSurfaceVariantSummary,modifier=Modifier.padding(start=5.dp,bottom=8.dp))
                            val arguments=record.optString("arguments")
                            val detail=listOf(arguments,if(running)source.phase else "",body).filter {it.isNotBlank()}
                                .distinct().joinToString("\n\n").ifBlank {"等待工具输出…"}
                            Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(18.dp)).background(colors.surfaceContainer)){
                                TerminalText(detail,Modifier.fillMaxSize())
                            }
                        }
                    }
                }else if(output)TerminalTaskOutput(source,Modifier.fillMaxSize().padding(bottom=10.dp))
                else TermuxCommandPane(ws,input,{input=it},{focused=it},Modifier.fillMaxSize())
            }
        }
        }
    }
}

@Composable private fun TerminalTaskOutput(source:TerminalSource,modifier:Modifier){
    val owner=LocalActivity.current as ComponentActivity
    val file by rememberUpdatedState(source.logFile)
    val tail by produceState("",source.job,source.running,source.title){
        value=""
        if(file==null)return@produceState
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
            do{
                value=withContext(Dispatchers.IO){
                    try{
                        val log=file?.invoke()
                        log?.let {readLogTail(it,consoleLimit)}.orEmpty()
                    }catch(e:java.io.IOException){e.localizedMessage.orEmpty()}
                    catch(e:SecurityException){e.localizedMessage.orEmpty()}
                    catch(e:IllegalStateException){e.localizedMessage.orEmpty()}
                    catch(_:IllegalArgumentException){"任务日志标识无效"}
                }
                if(source.running)delay(1800)
            }while(source.running)
        }
    }
    TerminalText(listOf(source.status,tail).filter(String::isNotBlank).joinToString("\n\n").ifBlank {"尚无任务输出"},modifier)
}

@Composable private fun TerminalText(value:String,modifier:Modifier){
    FollowingLog(value,modifier.fillMaxWidth().padding(horizontal=14.dp))
}

@Composable private fun TermuxCommandPane(ws:Workspace,input:String,edit:(String)->Unit,focus:(Boolean)->Unit,modifier:Modifier){
    val prefs=ws.preferences
    val pending by pref(prefs,"terminalPending","")
    val output by pref(prefs,"terminalOutput","")
    val review=checkNotNull(LocalReviewGate.current)
    val activeShell by TermuxRuntime.execution.collectAsState()
    var feedback by remember {mutableStateOf("")}
    var local by rememberSaveable {mutableStateOf(TermuxRuntime.supported(ws.context))}
    var job by remember {mutableStateOf<Job?>(null)}
    var setup by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val waiting=job!=null || pending.isNotEmpty()
    fun execute(){
        val command=input
        if(command.isBlank() || waiting)return
        val internal=local
        val engine=if(internal)"内置 Bash · AIDE 应用权限" else "外部 Termux"
        feedback="等待安全审查…"
        job=scope.launch {
            try{
                val args=JSONObject().put("command",command).put("engine",engine)
                if(!review.allow("terminal_command",args,project=ws.projectId)){
                    feedback="未通过安全审查，命令没有执行。"
                    return@launch
                }
                feedback="执行中…"
                if(internal){
                    val result=withContext(Dispatchers.IO){TermuxRuntime.execute(ws,command)}
                    prefs.edit().putString("terminalOutput",result.takeLast(consoleLimit)).apply()
                }else withContext(Dispatchers.IO){ws.runTerminalCommand(command)}
                feedback=""
            }catch(e:CancellationException){feedback="已取消";throw e}
            catch(e:Exception){feedback=e.localizedMessage.orEmpty()}
            finally{job=null}
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        if(ok)execute() else feedback="请在系统设置中允许 AIDE 运行 Termux 命令。"
    }
    fun send(){
        if(local && !TermuxRuntime.installed(ws.context)){setup=true;return}
        if(local || ws.context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED)execute()
        else permission.launch(termuxPermission)
    }
    Column(modifier){
        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
            var menu by remember {mutableStateOf(false)}
            Box(Modifier.weight(1f)){
                WorkbenchButton({menu=true},enabled=!waiting,emphasis=WorkbenchEmphasis.Quiet){
                    Text(if(local)"内置 Bash" else "外部 Termux");Glyph("down",16)
                }
                WorkbenchMenu(menu,{menu=false},listOf(
                    WorkbenchChoice("内置 Bash",TermuxRuntime.supported(ws.context),local){local=true;setup=false},
                    WorkbenchChoice("外部 Termux",true,!local){local=false;setup=false}))
            }
            if(local)WorkbenchButton({setup=!setup},enabled=!waiting,emphasis=WorkbenchEmphasis.Quiet){
                Text(if(setup)"返回命令" else "管理环境")
            }
        }
        if(local && setup){
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=12.dp,vertical=6.dp)){
                TermuxAccess(ws.context)
            }
            return@Column
        }
        TerminalText((if(local)activeShell else null) ?: feedback.ifBlank {if(pending.isNotEmpty())"等待 Termux 回传…" else output.ifBlank {
            if(!local)"使用独立 Termux 应用运行命令。"
            else if(TermuxRuntime.installed(ws.context))"Bash 已就绪 · 在当前项目目录以 AIDE 权限运行。"
            else "在 AIDE 权限下运行。首次使用请点「管理环境」部署 Bash。"
        }},Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
            top.yukonga.miuix.kmp.basic.TextField(input,edit,Modifier.weight(1f).onFocusChanged {focus(it.isFocused)},
                label="输入 Bash 命令",useLabelAsPlaceholder=true,singleLine=true,
                insideMargin=androidx.compose.ui.unit.DpSize(12.dp,8.dp),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),
                keyboardActions=KeyboardActions(onSend={if(input.isNotBlank() && !waiting)send()}))
            if(job!=null)WorkbenchIcon("close","取消执行",true){job?.cancel()}
            else if(pending.isEmpty())WorkbenchIcon("send","执行命令",input.isNotBlank()){send()}
            else WorkbenchIcon("close","停止等待回执",true){synchronized(prefs){
                if(prefs.getString("terminalPending",null)==pending)prefs.edit().remove("terminalPending")
                    .putString("terminalOutput","已停止等待。原命令仍可在 Termux 内运行。").apply()
            }}
        }
    }
}
