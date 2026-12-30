package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.LayoutDirection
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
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
    fun summary()=listOf(project+" · "+offlineLabel(type),offlineLabel(view.section)+view.path.takeIf {it.isNotBlank()}?.let {" · "+it}.orEmpty()+
        if(view.dirty)" · "+offlineText(R.string.chat_unsaved,"未保存") else "",branch.takeIf {it.isNotBlank()}?.let {offlineText(R.string.chat_workspace_branch,"分支 %1\$s",it)}.orEmpty(),
        offlineLabel("构建")+" · "+build.ifBlank {offlineText(R.string.chat_no_record,"暂无记录")}).filter {it.isNotBlank()}.joinToString("\n")
}

@Composable internal fun AssistantPermissions(settings:android.content.SharedPreferences,sandbox:SandboxSession){
    val groupSetting by pref(settings,"toolGroups",toolGroups.keys.joinToString(","))
    val deniedSetting by pref(settings,"agentDeniedTools","")
    val groups=groupSetting.split(",").filter {it in toolGroups}.toSet()
    val denied=deniedSetting.split(",").filter {it.isNotEmpty()}.toSet()
    SkydiveSettings(sandbox,groups.flatMap {toolGroups[it].orEmpty()}.toSet()-denied)
    ToolGrantSettings(settings)
    if(sandbox.ready && !sandbox.skydiveEnabled && sandbox.externalPackage==null) SettingsSection(uiString(R.string.chat_sandbox_session)){
        SettingsSwitch(uiString(R.string.chat_sandbox_inspection),sandbox.allowInspect){sandbox.allowInspect=it}
        SettingsSwitch(uiString(R.string.chat_sandbox_control),sandbox.allowInput){sandbox.allowInput=it}
    }
}

@Composable internal fun ToolGrantSettings(settings:android.content.SharedPreferences){
    var groupSetting by pref(settings,"toolGroups",toolGroups.keys.joinToString(","))
    var deniedSetting by pref(settings,"agentDeniedTools","")
    val groups=groupSetting.split(",").filter {it in toolGroups}.toSet()
    val denied=deniedSetting.split(",").filter {it.isNotEmpty()}.toSet()
    var expanded by rememberSaveable {mutableStateOf("")}
    SettingsSection(uiString(R.string.chat_tool_permissions)){
        toolGroups.forEach { (group,tools)->
            if(phoneTool in tools)return@forEach
            top.yukonga.miuix.kmp.basic.BasicComponent(title=chatLabel(group),
                summary=tools.count {it !in denied && group in groups}.toString()+" / "+tools.size,
                onClick={expanded=if(expanded==group)"" else group},
                endActions={
                    Glyph(if(expanded==group)"up" else "down",16)
                    Spacer(Modifier.width(12.dp))
                    top.yukonga.miuix.kmp.basic.Switch(group in groups,{on->
                        groupSetting=(if(on)groups+group else groups-group).joinToString(",")
                    },modifier=Modifier.semantics {contentDescription=uiString(R.string.chat_group_permissions, chatLabel(group))})
                })
            PanelExpansion(expanded==group){Column {tools.forEach {tool->
                top.yukonga.miuix.kmp.preference.CheckboxPreference(title=reviewTool(tool)?.title?.let(::chatLabel) ?: tool,checked=group in groups && tool !in denied,
                    enabled=group in groups,onCheckedChange={on->
                        deniedSetting=(if(on)denied-tool else denied+tool).joinToString(",")
                    })
            }}}
        }
    }
}

@Composable internal fun WorkspaceAssistant(visibility:MutableState<Boolean>,view:WorkspaceView,project:String,
    transcript:String,showTools:Boolean,input:String,edit:(String)->Unit,send:()->Unit,busy:Boolean,full:()->Unit,modelPicker:(@Composable ()->Unit)?=null) {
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
    // IME insets change every frame. Only recompose at the visibility boundary
    // or when a small viewport actually has to shrink the panel.
    val ime=WindowInsets.ime
    val bars=WindowInsets.navigationBars
    val keyboardInset=remember(density,ime,bars){derivedStateOf {
        with(density){(ime.getBottom(this)-bars.getBottom(this)).coerceAtLeast(0).toDp()}
    }}
    val hasIme by remember(keyboardInset){derivedStateOf {keyboardInset.value>0.dp}}
    var sawKeyboard by remember {mutableStateOf(false)}
    fun finishInput(){typing=false;sawKeyboard=false;keyboard?.hide();focus.clearFocus()}
    LaunchedEffect(hasIme,typing) {
        if(!typing)sawKeyboard=false else if(hasIme)sawKeyboard=true
        if(typing && !hasIme && sawKeyboard)finishInput()
    }
    fun close(){touch?.play(TouchCue.Close);finishInput();actionsOpen=false;open=false}
    if(context!=null)ChatActionSheet(actionsOpen && open,context,input,pick){actionsOpen=false}
    val backProgress=rememberBackPreview(open){if(typing)finishInput() else close()}
    // One reversible motion drives the sheet, its contents and the launch button.
    // Compose also resolves these transitions immediately at duration scale zero.
    val reveal=animateFloatAsState(if(open)1f else 0f,if(open)panelSpring() else panelDismiss(),label="助手展开")
    val lift=animateFloatAsState(if(typing)1f else 0f,panelSpring(),label="助手输入位置")
    val visible by remember(reveal,visibility){derivedStateOf {visibility.value || reveal.value>0f}}
    val showButton by remember(reveal){derivedStateOf {reveal.value<.52f}}
    LaunchedEffect(open){
        if(!open){
            if(typing)finishInput()
            actionsOpen=false
        }else{
            showFullAfterClose=false
            rebound?.cancel()
            if(drag.floatValue>0f)rebound=scope.launch {
                animate(drag.floatValue,0f,animationSpec=panelSpring()){v,_->drag.floatValue=v}
            }
        }
    }
    LaunchedEffect(visible,showFullAfterClose){
        if(!visible){
            rebound?.cancel()
            drag.floatValue=0f
            if(showFullAfterClose){showFullAfterClose=false;full()}
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
        val dock=dockInset()
        val pivot=if(LocalLayoutDirection.current==LayoutDirection.Ltr).93f else .07f
        val gap=WorkbenchGap
        val fullHeight=maxHeight
        val natural=if(fullHeight<480.dp)minOf(320.dp,fullHeight*.8f) else fullHeight/2
        val height by remember(keyboardInset,fullHeight,dock,visible){derivedStateOf {
            val bottom=if(visible)maxOf(dock,keyboardInset.value) else dock
            minOf(natural,(fullHeight-bottom-gap*2).coerceAtLeast(0.dp))
        }}
        val compact=height<220.dp
        RetainedWorkspacePanel(visible,Modifier.align(Alignment.TopCenter)){
            val settled by remember(reveal,lift,backProgress){derivedStateOf {
                reveal.value==1f && lift.value==(if(typing)1f else 0f) &&
                    backProgress.floatValue==0f && drag.floatValue==0f
            }}
            FloatingPanel(Modifier.padding(horizontal=workspaceGutter()-4.dp)
                .widthIn(max=top.yukonga.miuix.kmp.layout.BottomSheetDefaults.maxWidth).fillMaxWidth().height(height)
                .graphicsLayer {
                    // Keep the lower trailing corner near the button. Avoid a
                    // viewport-sized fade texture and backdrop work in motion.
                    val p=reveal.value.coerceIn(0f,1f)
                    transformOrigin=TransformOrigin(pivot,.94f)
                    scaleX=.77f+.23f*p
                    scaleY=.70f+.30f*p
                    compositingStrategy=CompositingStrategy.ModulateAlpha
                    alpha=p.part(.04f,.63f).ease()
                    val rest=(fullHeight-dock-height-gap).coerceAtLeast(gap)
                    val top=androidx.compose.ui.util.lerp(rest.toPx(),gap.toPx(),lift.value)
                    val ceiling=(fullHeight-keyboardInset.value-height-gap).coerceAtLeast(gap)
                    translationY=minOf(top,ceiling.toPx())+drag.floatValue+(1f-p)*size.height*.34f
                }
                .backPreview(backProgress)
                .then(if(open || !visible)Modifier else Modifier.blockExitingPanel()),settled=settled) {
                Column(Modifier.fillMaxSize()){
                    val maxDrag=with(density){height.toPx()}
                    if(!compact)PanelHandle(uiString(R.string.chat_collapse_assistant),Modifier.draggable(
                        state=rememberDraggableState {delta->drag.floatValue=(drag.floatValue+delta).coerceIn(0f,maxDrag)},
                        orientation=Orientation.Vertical,onDragStarted={rebound?.cancel()},onDragStopped={velocity->
                            val dismiss=drag.floatValue>with(density){48.dp.toPx()} || velocity>with(density){680.dp.toPx()}
                            if(dismiss && !typing)close() else {
                                if(dismiss)finishInput()
                                rebound=scope.launch {animate(drag.floatValue,0f,animationSpec=panelSpring()){v,_->drag.floatValue=v}}
                            }
                        })){if(typing)finishInput() else close()}
                    val location=view.path.trimEnd('/').substringAfterLast('/').ifBlank {view.section}
                    val emptyChat=transcript.isBlank()
                    val detail=if(emptyChat)project+" · "+view.section else
                        location+if(view.dirty)" · "+uiString(R.string.chat_unsaved) else ""
                    WorkspacePanelHeader(uiString(R.string.chat_workspace_helper),detail.takeUnless {compact},if(compact)null else "assistant"){
                        if(visible && !compact)modelPicker?.invoke()
                        ActionIcon("expand",uiString(R.string.chat_full_chat)){showFullAfterClose=true;close()}
                        ActionIcon("close",uiString(R.string.chat_collapse_helper)){close()}
                    }
                    Box(Modifier.fillMaxWidth().weight(1f).graphicsLayer {
                        val p=reveal.value.part(.18f,.88f).ease()
                        compositingStrategy=CompositingStrategy.ModulateAlpha
                        alpha=p
                        translationY=(1f-p)*14.dp.toPx()
                    },contentAlignment=Alignment.Center){
                        if(visible || emptyChat)ChatSwap(emptyChat,Modifier.fillMaxSize(),Alignment.Center){empty->
                            if(empty){
                                if(!compact)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                                    WorkspaceStatusCard(view,location,input.isBlank() && !busy){
                                        edit(uiString(R.string.chat_workspace_status))
                                        send()
                                    }
                                }
                            }else conversationState.SaveableStateProvider(LocalTimeline.current?.data?.thread ?: "recent"){
                                Conversation(transcript,showTools,recent=true,inputEvents=inputEvents,modifier=Modifier.fillMaxSize().padding(horizontal=16.dp))
                            }
                        }
                    }
                    if(context!=null && visible){
                        ChatAttachments(context)
                        ChatSlot(context.takeIf {busy}){controls->ChatProgress(controls)}
                        ChatActionSuggestions(context,if(busy)"" else input,pick,minOf(128.dp,height*.32f))
                    }
                    // Retain the draft while parked, not the running flow animation.
                    val signal=if(!visible)ChatSignal.Idle else context?.signal ?: if(busy)ChatSignal.Running else ChatSignal.Idle
                    PromptDock { ComposerSurface(signal,
                        null,{androidx.compose.ui.geometry.Offset.Zero},Modifier.padding(horizontal=10.dp,vertical=4.dp)){
                        Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=3.dp),
                            horizontalArrangement=Arrangement.spacedBy(3.dp),verticalAlignment=Alignment.CenterVertically){
                            AnimatedVisibility(!busy && context!=null){
                                ActionIcon("plus",uiString(R.string.chat_context_open),!busy){finishInput();actionsOpen=true}
                            }
                            val draft=rememberSpeechDraft(input,{if(it!=input)inputEvents.tryEmit(Unit);edit(it)})
                            ChatDraftField(draft,uiString(R.string.chat_ask_workspace),uiString(R.string.chat_ask_workspace),if(compact)1 else 3,
                                Modifier.weight(1f).onFocusChanged {typing=it.isFocused;if(typing)inputEvents.tryEmit(Unit)}.padding(vertical=14.dp),fill=fill)
                            ChatDictation(draft,project to LocalTimeline.current?.data?.thread,open && visible){
                                ChatSubmitActions(input,busy,context?.steer,context?.stop,uiString(R.string.chat_send_workspace),send)
                            }
                        }
                    }}
                }
            }
        }
        if(showButton && !showFullAfterClose){
            val colors=MaterialTheme.colorScheme
            val tint=remember(colors){readable(colors.surface,colors.primary)}
            Box(Modifier.align(Alignment.BottomEnd).padding(end=workspaceGutter(),bottom=dock+gap)
                .graphicsLayer {
                    val fraction=reveal.value.part(0f,.52f).ease()
                    translationY=-(keyboardInset.value-dock).coerceAtLeast(0.dp).toPx()
                    alpha=1f-fraction
                    scaleX=1f-.33f*fraction
                    scaleY=scaleX
                    rotationZ=-12f*fraction
                }.then(if(open)Modifier.blockExitingPanel() else Modifier)){
                top.yukonga.miuix.kmp.basic.FloatingActionButton({
                    touch?.play(TouchCue.Open)
                    focus.clearFocus()
                    keyboard?.hide()
                    open=true
                },minWidth=48.dp,minHeight=48.dp,
                    containerColor=top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.primary){
                    Glyph("assistant",24,uiString(R.string.chat_workspace_helper),tint=tint)
                }
            }
        }
    }
}

// Show what the assistant will see without replacing a draft from the full chat.
@Composable private fun WorkspaceStatusCard(view:WorkspaceView,location:String,canAsk:Boolean,ask:()->Unit){
    val colors=MaterialTheme.colorScheme
    val label=if(canAsk)uiString(R.string.chat_workspace_status) else uiString(R.string.chat_workspace)
    Row(Modifier.padding(horizontal=16.dp).widthIn(max=360.dp).fillMaxWidth()
        .clip(workspaceShape()).background(colors.onSurface.copy(alpha=.065f))
        .then(if(canAsk)Modifier.clickable(onClickLabel=label,onClick=ask) else Modifier)
        .padding(horizontal=14.dp,vertical=12.dp),
        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
        when {
            view.section=="Git"->WorkspaceIcon("graph")
            view.path.isBlank()->WorkspaceIcon("files")
            else->WorkspaceFileIcon(view.path,view.section=="文件")
        }
        Column(Modifier.weight(1f)){
            Text(location,style=workspaceBody(),color=colors.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
            ChatSwap(label){text->
                Text(text,style=workspaceMeta(),color=if(canAsk)colors.primary else colors.onSurfaceVariant)
            }
        }
        if(view.dirty)WorkspaceBadge(uiString(R.string.chat_unsaved))
        AnimatedVisibility(canAsk,enter=fadeIn(tween(145))+expandHorizontally(panelSpring()),
            exit=fadeOut(tween(100))+shrinkHorizontally(panelDismiss())){
            Glyph("right",18,tint=colors.onSurfaceVariant)
        }
    }
}
