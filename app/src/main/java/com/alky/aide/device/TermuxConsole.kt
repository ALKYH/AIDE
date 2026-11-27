package com.alky.aide

import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

private const val consoleLimit=12_000

internal fun finishTerminalCommand(prefs:SharedPreferences,id:String,result:Bundle?){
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
    val logFile:(()->File?)?=null)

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
    WorkbenchIcon("term","打开 Bash 命令行",true){beforeOpen();host.value=current}
}

@Composable internal fun TerminalHost(ws:Workspace,content:@Composable ()->Unit){
    val selected=remember(ws){mutableStateOf<State<TerminalSource>?>(null)}
    CompositionLocalProvider(LocalTerminal provides selected){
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
    var results by remember(source.title){mutableStateOf(false)}
    var x by rememberSaveable {mutableFloatStateOf(.5f)}
    var y by rememberSaveable {mutableFloatStateOf(.54f)}
    val density=LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime)).padding(6.dp)){
        val width=minOf(maxWidth*.87f,500.dp)
        val height=minOf(maxHeight,if(maxHeight<320.dp)maxHeight else minOf(350.dp,maxHeight*.62f))
        val dx=with(density){(maxWidth-width).toPx()};val dy=with(density){(maxHeight-height).toPx()}
        val shape=RoundedCornerShape(22.dp)
        AnimatedVisibility(visibleState=visibility,modifier=Modifier.offset {IntOffset((x*dx).roundToInt(),(y*dy).roundToInt())},
            enter=fadeIn(panelSpring())+scaleIn(panelSpring(),initialScale=.94f),
            exit=fadeOut(panelDismiss())+scaleOut(panelDismiss(),targetScale=.94f)){
        Column(Modifier.size(width,height).then(if(visibility.targetState)Modifier else Modifier.blockExitingPanel())
            .shadow(8.dp,shape).clip(shape).background(colors.surfaceContainer.copy(alpha=.89f))
            .border(1.dp,colors.onSurface.copy(alpha=.14f),shape)
            .pointerInput(Unit){awaitPointerEventScope {while(true)awaitPointerEvent()}}
            .semantics {paneTitle="Termux 命令行浮窗"}){
            Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.weight(1f).heightIn(min=48.dp).semantics {contentDescription="拖动 Termux 浮窗"}
                    .pointerInput(dx,dy){detectDragGestures {change,delta->
                        change.consume()
                        if(dx>0)x=(x+delta.x/dx).coerceIn(0f,1f)
                        if(dy>0)y=(y+delta.y/dy).coerceIn(0f,1f)
                    }}.padding(start=8.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Glyph("term",19,tint=colors.primary)
                    Text("Termux · "+source.title,style=MiuixTheme.textStyles.subtitle,color=colors.onSurface,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(source.status.isNotBlank() || source.logFile!=null)WorkbenchIcon(if(results)"term" else "files",
                    if(results)"返回命令行" else "查看运行结果",true){results=!results;if(results && focused)keyboard?.hide()}
                WorkbenchIcon("close","关闭 Termux 浮窗",true){dismiss()}
            }
            PanelSwap(results,Modifier.fillMaxWidth().weight(1f),direction={_,to->if(to)1 else -1}){output->
                if(output)TerminalTaskOutput(source,Modifier.fillMaxSize())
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
                        if(log==null || !log.isFile)"" else RandomAccessFile(log,"r").use {
                            val n=minOf(it.length(),consoleLimit.toLong()).toInt()
                            it.seek(it.length()-n);ByteArray(n).also(it::readFully).toString(Charsets.UTF_8)
                        }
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
    Box(modifier.fillMaxWidth().padding(horizontal=14.dp).verticalScroll(rememberScrollState())){
        SelectionContainer {Text(value,style=MiuixTheme.textStyles.body2,fontFamily=FontFamily.Monospace,color=MiuixTheme.colorScheme.onSurface)}
    }
}

@Composable private fun TermuxCommandPane(ws:Workspace,input:String,edit:(String)->Unit,focus:(Boolean)->Unit,modifier:Modifier){
    val prefs=ws.preferences
    val pending by pref(prefs,"terminalPending","")
    val output by pref(prefs,"terminalOutput","")
    var feedback by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    fun execute(){
        val command=input
        if(command.isBlank() || pending.isNotEmpty())return
        feedback=""
        scope.launch {
            try{withContext(Dispatchers.IO){ws.runTerminalCommand(command)}}
            catch(e:CancellationException){throw e}
            catch(e:Exception){feedback=e.localizedMessage.orEmpty()}
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        if(ok)execute() else feedback="请在系统设置中允许 AIDE 运行 Termux 命令。"
    }
    fun send(){
        if(ws.context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED)execute()
        else permission.launch(termuxPermission)
    }
    Column(modifier){
        TerminalText(feedback.ifBlank {if(pending.isNotEmpty())"等待 Termux 回传…" else output.ifBlank {"输入 Bash 命令，回车执行。"}},Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
            top.yukonga.miuix.kmp.basic.TextField(input,edit,Modifier.weight(1f).onFocusChanged {focus(it.isFocused)},
                label="Termux 命令",useLabelAsPlaceholder=true,singleLine=true,
                insideMargin=androidx.compose.ui.unit.DpSize(12.dp,8.dp),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),
                keyboardActions=KeyboardActions(onSend={if(input.isNotBlank() && pending.isEmpty())send()}))
            if(pending.isEmpty())WorkbenchIcon("send","执行命令",input.isNotBlank()){send()}
            else WorkbenchIcon("close","停止等待回执",true){synchronized(prefs){
                if(prefs.getString("terminalPending",null)==pending)prefs.edit().remove("terminalPending")
                    .putString("terminalOutput","已停止等待。原命令仍可在 Termux 内运行。").apply()
            }}
        }
    }
}
