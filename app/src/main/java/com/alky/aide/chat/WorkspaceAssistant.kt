package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.animation.core.animate
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal data class WorkspaceView(val section:String,val path:String="",val dirty:Boolean=false,val excerpt:String="")
internal data class WorkspaceContext(val project:String,val type:String,val view:WorkspaceView,val build:String,val branch:String="") {
    fun data(read:Boolean)=JSONObject().put("project",project).put("type",type).put("view",view.section)
        .put("file",view.path).put("unsaved",view.dirty).put("build",build).put("branch",branch)
        .apply { if(read && view.excerpt.isNotBlank())put("visibleSource",view.excerpt.take(3200)) }
    fun summary()=listOf(project+" · "+type,view.section+view.path.takeIf {it.isNotBlank()}?.let {" · "+it}.orEmpty()+
        if(view.dirty)"（未保存）" else "",branch.takeIf {it.isNotBlank()}?.let {"分支 "+it}.orEmpty(),
        "构建 · "+build.ifBlank {"暂无记录"}).filter {it.isNotBlank()}.joinToString("\n")
}

@Composable internal fun AssistantPermissions(settings:android.content.SharedPreferences,sandbox:SandboxSession){
    var groupSetting by pref(settings,"toolGroups",toolGroups.keys.joinToString(","))
    var deniedSetting by pref(settings,"agentDeniedTools","")
    val groups=groupSetting.split(",").filter {it in toolGroups}.toSet()
    val denied=deniedSetting.split(",").filter {it.isNotEmpty()}.toSet()
    var expanded by rememberSaveable {mutableStateOf("")}
    SkydiveSettings(sandbox,groups.flatMap {toolGroups[it].orEmpty()}.toSet()-denied)
    SettingsSection("工具权限"){
        toolGroups.forEach { (group,tools)->
            if(phoneTool in tools)return@forEach
            top.yukonga.miuix.kmp.basic.BasicComponent(title=group,
                summary=tools.count {it !in denied && group in groups}.toString()+" / "+tools.size,
                onClick={expanded=if(expanded==group)"" else group},
                endActions={
                    Glyph(if(expanded==group)"up" else "down",16)
                    Spacer(Modifier.width(12.dp))
                    top.yukonga.miuix.kmp.basic.Switch(group in groups,{on->
                        groupSetting=(if(on)groups+group else groups-group).joinToString(",")
                    },modifier=Modifier.semantics {contentDescription=group+"权限"})
                })
            PanelExpansion(expanded==group){Column {tools.forEach {tool->
                top.yukonga.miuix.kmp.preference.CheckboxPreference(title=tool,checked=group in groups && tool !in denied,
                    enabled=group in groups,onCheckedChange={on->
                        deniedSetting=(if(on)denied-tool else denied+tool).joinToString(",")
                    })
            }}}
        }
    }
    if(sandbox.ready && !sandbox.skydiveEnabled && sandbox.externalPackage==null) SettingsSection("当前沙箱会话"){
        SettingsSwitch("允许助手观察画面和控件",sandbox.allowInspect){sandbox.allowInspect=it}
        SettingsSwitch("允许助手操作",sandbox.allowInput){sandbox.allowInput=it}
    }
}

@Composable internal fun WorkspaceAssistant(visibility:MutableState<Boolean>,view:WorkspaceView,project:String,
    transcript:String,showTools:Boolean,input:String,edit:(String)->Unit,send:()->Unit,busy:Boolean,full:()->Unit) {
    var open by visibility
    val touch=LocalTouch.current
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    var typing by remember {mutableStateOf(false)}
    val density=LocalDensity.current
    val drag=remember {mutableFloatStateOf(0f)}
    val scope=rememberCoroutineScope()
    var rebound by remember {mutableStateOf<Job?>(null)}
    var showFullAfterClose by remember {mutableStateOf(false)}
    var actionsOpen by rememberSaveable {mutableStateOf(false)}
    val context=LocalChatControls.current
    val inputEvents=rememberChatInputEvents()
    val fill=remember(open,LocalTimeline.current?.data?.thread){PromptFill()}
    val pick=rememberPromptPicker(fill,edit)
    val conversationState=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val ime=with(density){WindowInsets.ime.getBottom(this).toDp()}
    val nav=with(density){WindowInsets.navigationBars.getBottom(this).toDp()}
    val hasIme=ime>nav
    var sawKeyboard by remember {mutableStateOf(false)}
    fun finishInput(){typing=false;sawKeyboard=false;keyboard?.hide();focus.clearFocus()}
    LaunchedEffect(hasIme,typing) {
        if(typing && hasIme)sawKeyboard=true
        if(typing && !hasIme && sawKeyboard)finishInput()
    }
    LaunchedEffect(open){if(!open && typing)finishInput()}
    fun close(){touch?.play(TouchCue.Close);finishInput();actionsOpen=false;open=false}
    if(context!=null)ChatActionSheet(actionsOpen && open,context,input,pick){actionsOpen=false}
    val backProgress=rememberBackPreview(open){if(typing)finishInput() else close()}
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
        val bottom=if(hasIme)(ime-nav).coerceAtLeast(0.dp) else dockInset()
        val gap=8.dp
        val available=(maxHeight-bottom-gap*2).coerceAtLeast(0.dp)
        val height=minOf(available,if(maxHeight<480.dp)minOf(320.dp,maxHeight*.8f) else maxHeight/2)
        val compact=height<220.dp
        val targetY=if(typing)gap else (maxHeight-bottom-height-gap).coerceAtLeast(0.dp)
        val y=animateDpAsState(targetY,panelSpring(),label="助手位置")
        androidx.compose.animation.AnimatedVisibility(!open,modifier=Modifier.align(Alignment.BottomEnd).padding(end=WorkbenchGutter,bottom=bottom+WorkbenchGap),
            enter=androidx.compose.animation.scaleIn(panelSpring())+androidx.compose.animation.fadeIn(panelSpring()),
            exit=androidx.compose.animation.scaleOut(panelDismiss())+androidx.compose.animation.fadeOut(panelDismiss())){
        top.yukonga.miuix.kmp.basic.FloatingActionButton({touch?.play(TouchCue.Open);focus.clearFocus();keyboard?.hide();rebound?.cancel();drag.floatValue=0f;open=true},
            minWidth=48.dp,minHeight=48.dp,
            containerColor=top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.primary) {Glyph("chat",24,"工作区助手",tint=MaterialTheme.colorScheme.onPrimary)}
        }
        val hiddenY=maxHeight
        val slide=animateFloatAsState(if(open)1f else 0f,if(open)panelSpring() else panelDismiss(),label="助手滑动")
        val exiting by remember(slide){derivedStateOf {slide.value>0f}}
        LaunchedEffect(open,exiting){
            if(!open && !exiting && showFullAfterClose){showFullAfterClose=false;full()}
        }
        RetainedWorkspacePanel(open || exiting,Modifier.align(Alignment.TopCenter)){
            val settled by remember(slide,y,targetY,backProgress){derivedStateOf {
                slide.value==1f && y.value==targetY && backProgress.floatValue==0f && drag.floatValue==0f
            }}
            FloatingPanel(Modifier.padding(horizontal=12.dp)
                .widthIn(max=top.yukonga.miuix.kmp.layout.BottomSheetDefaults.maxWidth).fillMaxWidth().height(height)
                .graphicsLayer {
                    val top=if(typing)y.value.coerceAtMost((available-height+gap).coerceAtLeast(0.dp)) else y.value
                    translationY=androidx.compose.ui.util.lerp(hiddenY.toPx(),top.toPx(),slide.value)+drag.floatValue*slide.value
                }
                .backPreview(backProgress),settled=settled) {
                Column(Modifier.fillMaxSize()){
                    val maxDrag=with(density){height.toPx()}
                    if(!compact)PanelHandle("收起助手面板",Modifier.draggable(
                        state=rememberDraggableState {delta->drag.floatValue=(drag.floatValue+delta).coerceIn(0f,maxDrag)},
                        orientation=Orientation.Vertical,onDragStarted={rebound?.cancel()},onDragStopped={velocity->
                            val dismiss=drag.floatValue>with(density){48.dp.toPx()} || velocity>with(density){680.dp.toPx()}
                            if(dismiss && !typing)close() else {
                                if(dismiss)finishInput()
                                rebound=scope.launch {animate(drag.floatValue,0f,animationSpec=panelSpring()){v,_->drag.floatValue=v}}
                            }
                        })){if(typing)finishInput() else close()}
                    WorkspacePanelHeader("工作区助手",
                        view.path.ifBlank {project+" · "+view.section}.takeUnless {compact}){
                        ActionIcon("expand","查看完整对话"){showFullAfterClose=true;close()}
                        ActionIcon("close","收起工作区助手"){close()}
                    }
                    if(!open && !exiting && transcript.isNotBlank())Spacer(Modifier.weight(1f))
                    else if(transcript.isBlank())Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){
                        WorkbenchButton({edit("查看工作区状态");send()},emphasis=WorkbenchEmphasis.Secondary){Text("查看工作区状态")}
                    }else conversationState.SaveableStateProvider(LocalTimeline.current?.data?.thread ?: "recent"){
                        Conversation(transcript,showTools,recent=true,inputEvents=inputEvents,modifier=Modifier.fillMaxWidth().weight(1f).padding(horizontal=16.dp))
                    }
                    if(context!=null && (open || exiting)){
                        PanelExpansion(!compact && !busy && context.codex && context.levels.isNotEmpty()){
                            EffortPicker(context,!busy)
                        }
                        ChatAttachments(context)
                        ChatSlot(context.takeIf {busy}){controls->ChatProgress(controls)}
                        ChatActionSuggestions(context,if(busy)"" else input,pick,minOf(128.dp,height*.32f))
                    }
                    PromptDock { ComposerSurface(context?.signal ?: if(busy)ChatSignal.Running else ChatSignal.Idle,
                        null,{androidx.compose.ui.geometry.Offset.Zero},Modifier.padding(horizontal=10.dp,vertical=4.dp)){
                        Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=3.dp),
                            horizontalArrangement=Arrangement.spacedBy(3.dp),verticalAlignment=Alignment.CenterVertically){
                            AnimatedVisibility(!busy && context!=null){
                                ActionIcon("plus","添加上下文与操作",!busy){finishInput();actionsOpen=true}
                            }
                            val draft=rememberSpeechDraft(input,{if(it!=input)inputEvents.tryEmit(Unit);edit(it)})
                            ChatDraftField(draft,"询问当前工作区","询问当前工作区",if(compact)1 else 3,
                                Modifier.weight(1f).onFocusChanged {typing=it.isFocused;if(typing)inputEvents.tryEmit(Unit)}.padding(vertical=14.dp),fill=fill)
                            if(open)SpeechButton(draft,project to LocalTimeline.current?.data?.thread)
                            ChatSubmitActions(input,busy,context?.steer,context?.stop,"发送工作区消息",send)
                        }
                    }}
                }
            }
        }
    }
}
