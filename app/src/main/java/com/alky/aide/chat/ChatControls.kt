package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ChatControls(
    val attachments: List<ChatAttachment>, val remove: (ChatAttachment)->Unit,
    val attach: (String)->Unit, val selection:(()->Unit)?, val currentPath: String, val files: ()->List<String>,
    val codex: Boolean, val resumable: Boolean, val reviewable: Boolean,
    val phase: String, val plan: List<String>, val usage: ContextUsage?,
    val steer: (() -> Unit)?, val stop: (() -> Unit)?, val command:(String)->Unit,
    val commits: ()->List<GitNode>, val levels:List<String>, val effort:String?, val chooseEffort:(String)->Unit, val openQuestion:(()->Unit)?,
    val deviceFiles:List<DeviceChatFile>, val removeDevice:(DeviceChatFile)->Unit,val pickDevice:()->Unit,val preparingFiles:Boolean,
    val question:AgentQuestion?=null,val allowsQuestions:Boolean=codex,val signal:ChatSignal=ChatSignal.Idle
)
internal val LocalChatControls = compositionLocalOf<ChatControls?> { null }

@Composable internal fun ChatAttachments(c:ChatControls) {
    if(c.preparingFiles)Text("正在读取附件…",style=MiuixTheme.textStyles.footnote1)
    if(c.attachments.isNotEmpty() || c.deviceFiles.isNotEmpty())Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        c.deviceFiles.forEach { file->ChatChip("file",file.name,"移除设备附件 "+file.name){c.removeDevice(file)} }
        c.attachments.forEach {attachment->
            ChatChip(if(attachment.label==attachment.path)"file" else "code",attachment.displayLabel,
                "移除附件 "+attachment.label){c.remove(attachment)}
        }
    }
}

@Composable internal fun ChatChip(icon:String,label:String,removeLabel:String,remove:()->Unit){
    WorkbenchButton(remove,modifier=Modifier.widthIn(max=240.dp).semantics {contentDescription=removeLabel},
        emphasis=WorkbenchEmphasis.Secondary){
        Glyph(icon,16)
        Spacer(Modifier.width(6.dp))
        Text(label,Modifier.weight(1f,fill=false),style=MiuixTheme.textStyles.footnote1,
            maxLines=1,overflow=TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        Glyph("close",14)
    }
}

@Composable internal fun rememberDismissChatInput():()->Unit {
    val keyboard=androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus=androidx.compose.ui.platform.LocalFocusManager.current
    return remember(keyboard,focus){{keyboard?.hide();focus.clearFocus()}}
}

@Composable internal fun ChatSubmitActions(input:String,busy:Boolean,steer:(()->Unit)?,stop:(()->Unit)?,
    sendLabel:String,send:()->Unit){
    val c=LocalChatControls.current
    val dismissInput=rememberDismissChatInput()
    val submit={dismissInput();send()}
    val ready=(input.isNotBlank() || c?.deviceFiles?.isNotEmpty()==true) && c?.preparingFiles!=true
    val queue=LocalPromptActions.current
    if(stop!=null || holdingQueueButton()){
        // Grow towards the draft, keeping the stop target stationary.
        AnimatedVisibility(visible=steer!=null && input.isNotBlank() || queue!=null && ready,
            enter=expandHorizontally(tween(240),expandFrom=Alignment.End)+fadeIn(tween(170))+scaleIn(tween(230),initialScale=.82f),
            exit=shrinkHorizontally(tween(190),shrinkTowards=Alignment.End)+fadeOut(tween(130))+scaleOut(tween(180),targetScale=.86f)){
            Row(verticalAlignment=Alignment.CenterVertically){
                if(steer!=null && (input.isNotBlank() || transition.targetState!=EnterExitState.Visible))
                    ActionIcon("steer","补充本轮要求",input.isNotBlank(),onClick={dismissInput();steer()})
                if(queue!=null)Box(Modifier.size(56.dp),contentAlignment=Alignment.Center){
                    QueueSendButton("排队发送",ready,true,submit)
                }
            }
        }
        if(stop!=null)ContextRing(c?.usage){WorkbenchIcon("stop","停止",true,click=stop)}
        else Spacer(Modifier.size(56.dp))
    }else{
        ContextRing(c?.usage,hint=!ready || queue==null){
            QueueSendButton(sendLabel,ready && (!busy || queue!=null),busy,submit)
        }
    }
}

@Composable internal fun ChatProgress(c:ChatControls,main:Boolean=false){
    if(c.question!=null && main)return
    var lastPhase by remember {mutableStateOf("")}
    if(c.phase.isNotBlank())SideEffect {lastPhase=c.phase}
    PanelExpansion(c.phase.isNotBlank()){
        val phase=c.phase.ifBlank {lastPhase}
        androidx.compose.animation.Crossfade(phase,animationSpec=androidx.compose.animation.core.tween(155),label="执行阶段"){text->
            Text(text,Modifier.fillMaxWidth().padding(horizontal=if(main)2.dp else 10.dp,vertical=4.dp),
                maxLines=1,overflow=TextOverflow.Ellipsis,style=chatLabel(),color=MiuixTheme.colorScheme.primary)
        }
    }
    c.openQuestion?.let { open ->
        WorkbenchButton(open,emphasis=WorkbenchEmphasis.Secondary){Text("回答问题")}
    }
    val live=c.plan.isNotEmpty() && LocalTimeline.current?.busy==true
    var lastPlan by remember {mutableStateOf(emptyList<String>())}
    if(live)SideEffect {lastPlan=c.plan}
    PanelExpansion(live){ChatPlan(if(live)c.plan else lastPlan,live=true)}
}

@Composable internal fun ChatActionSuggestions(c:ChatControls,input:String,edit:(String)->Unit,maxHeight:Dp) {
    val show=input.startsWith("/") && input.none(Char::isWhitespace) &&
        studioSkills.none {it.command==input} && input !in listOf("/compact","/review","/clarify","/device","/phone-use","/skydive")
    var last by remember {mutableStateOf("")}
    if(show)SideEffect {last=input.drop(1)}
    PanelExpansion(show){
        Column(Modifier.heightIn(max=maxHeight).animateContentSize(panelSpring()).verticalScroll(rememberScrollState())){
            ChatActionList(c,if(show)input.drop(1) else last,edit,close={},consumeTrigger={edit("")})
        }
    }
}

@Composable internal fun ChatActionSheet(show:Boolean,c:ChatControls,draft:String,edit:(String)->Unit,close:()->Unit) {
    top.yukonga.miuix.kmp.window.WindowBottomSheet(show=show,title="上下文与操作",
        onDismissRequest=close,insideMargin=androidx.compose.ui.unit.DpSize(WorkbenchGutter,WorkbenchGap)){
        val height=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
        Column(Modifier.fillMaxWidth().heightIn(max=height*.5f).verticalScroll(rememberScrollState())
            .navigationBarsPadding(),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            ChatActionList(c,"",{ command ->
                val keepText=draft.isNotBlank() && !draft.trimStart().startsWith("/") &&
                    (command=="/clarify" || command=="/phone-use" || command=="/device" || command.startsWith("/review"))
                edit(if(keepText) command+"\n"+draft else command)
            },close,grouped=true)
        }
    }
}

@Composable internal fun ChatActionRow(icon:String,title:String,summary:String="",opensPage:Boolean=false,
    change:TurnChange?=null,click:()->Unit){
    BasicComponent(title=title,summary=summary.ifBlank {null},onClick=click,role=Role.Button,
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),
        insideMargin=PaddingValues(horizontal=14.dp,vertical=8.dp),
        startAction={Box(Modifier.padding(end=12.dp)){Glyph(icon,20,tint=MiuixTheme.colorScheme.onSurface)}},
        endActions={
            if(change!=null)LineCounts(change.added,change.deleted)
            if(opensPage)Glyph("right",16,tint=MiuixTheme.colorScheme.onSurfaceVariantSummary)
        })
}

@Composable private fun ChatSectionTitle(title:String){
    SmallTitle(title,modifier=Modifier.semantics {heading()},
        insideMargin=PaddingValues(start=12.dp,top=6.dp,bottom=2.dp))
}

@Composable private fun ChatActionGroup(grouped:Boolean,title:String?,content:@Composable ColumnScope.()->Unit){
    if(grouped){
        if(title!=null)ChatSectionTitle(title)
        val colors=MiuixTheme.colorScheme
        val surface=androidx.compose.ui.graphics.lerp(colors.surfaceContainer,colors.onSurface,.055f)
        Card(Modifier.fillMaxWidth(),colors=CardDefaults.defaultColors(color=surface),content=content)
    }else Column(content=content)
}

private val projectShortcuts=studioSkills.filter {it.command=="/test" || it.command=="/kotlin-run"}
private val otherChatSkills=studioSkills-projectShortcuts.toSet()
private fun StudioSkill.actionTitle()=if(command=="/kotlin-run")"Kotlin 构建并运行" else name
private fun StudioSkill.actionIcon()=if(command=="/kotlin-run")"play" else icon

@Composable private fun ProjectShortcut(item:StudioSkill,modifier:Modifier,pick:(String)->Unit){
    WorkbenchButton({pick(item.command)},modifier.semantics {contentDescription=item.actionTitle()},emphasis=WorkbenchEmphasis.Secondary){
        Glyph(item.actionIcon(),20,tint=MiuixTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text(if(item.command=="/kotlin-run")"运行 Kotlin" else item.name,style=MiuixTheme.textStyles.button)
    }
}

@Composable private fun ChatActionList(c:ChatControls,query:String,edit:(String)->Unit,close:()->Unit,
    grouped:Boolean=false,consumeTrigger:()->Unit={}) {
    var page by remember {mutableStateOf("")}
    PanelSwap(page,Modifier.fillMaxWidth(),direction={_,next->if(next.isEmpty())-1 else 1}){shown->
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(if(grouped)WorkbenchGap else 0.dp)){
            var filter by remember(shown){mutableStateOf("")}
            fun matches(name:String,command:String) = query.isBlank() || name.contains(query,true) || command.contains(query,true)
            fun pick(cmd:String){close();edit(cmd)}
            when(shown){
                "工具" -> {
                    Row(verticalAlignment=Alignment.CenterVertically){
                        ActionIcon("back","返回上下文与操作"){page=""}
                        ChatSectionTitle("工具")
                    }
                    ChatActionGroup(grouped,null){
                        ChatActionRow("device","手机操作","自动打开应用、跨应用执行任务",opensPage=true){
                            close();c.command("/device")
                        }
                        if(c.codex)ChatActionRow("code","phone-use 调试","观察或操作已连接的调试应用"){pick("/phone-use")}
                        projectShortcuts.forEach {item->ChatActionRow(item.actionIcon(),item.actionTitle(),item.command){pick(item.command)}}
                    }
                }
                "项目文件","审查指定提交" -> {
                    Row(verticalAlignment=Alignment.CenterVertically){
                        ActionIcon("back","返回上下文与操作"){page=""}
                        Box(Modifier.weight(1f)){Field(filter,{filter=it},"搜索"+shown)}
                    }
                    var error by remember(shown){mutableStateOf("")}
                    val entries by produceState<List<Pair<String,String>>>(emptyList(),shown){
                        try {
                            value=withContext(Dispatchers.IO){
                                if(shown=="项目文件") c.files().map {it to it}
                                else c.commits().map {it.id to (it.id.take(8)+" · "+it.title)}
                            }
                        } catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){error=e.message ?: "无法读取项目"}
                    }
                    if(error.isNotEmpty())Text(error)
                    entries.asSequence().filter {it.second.contains(filter,true)}.take(50).forEach {(id,title)->
                        ChatActionRow(if(shown=="项目文件")"file" else "graph",title){
                            if(shown=="项目文件"){c.attach(id);consumeTrigger();close()}else pick("/review "+id)
                        }
                    }
                }
                else -> {
                    ChatActionGroup(grouped,null){
                        if(grouped)ChatActionRow("tools","工具","手机操作、调试与构建",opensPage=true){page="工具"}
                        else if(matches("手机操作","/device"))ChatActionRow("device","手机操作","/device",opensPage=true){
                            close();c.command("/device")
                        }
                        if(matches("设备文件","上传"))ChatActionRow("file","从设备选择文件","最多 4 个，共 8 MiB，发送时上传"){
                            consumeTrigger();close();c.pickDevice()
                        }
                        if(c.currentPath.isNotEmpty() && matches("当前文件","@"))ChatActionRow("file","当前文件",c.currentPath.substringAfterLast('/')){
                            c.attach(c.currentPath);consumeTrigger();close()
                        }
                        if(c.selection!=null && matches("编辑器选区","@"))ChatActionRow("code","编辑器选区"){c.selection();consumeTrigger();close()}
                        if(matches("项目文件","@"))ChatActionRow("files","项目文件",opensPage=true){page="项目文件"}
                    }
                    if(grouped){
                        ChatSectionTitle("项目操作")
                        BoxWithConstraints(Modifier.fillMaxWidth()){
                            val fontScale=androidx.compose.ui.platform.LocalDensity.current.fontScale
                            if(maxWidth>=290.dp*fontScale){
                                Row(horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                                    projectShortcuts.forEach {ProjectShortcut(it,Modifier.weight(1f),::pick)}
                                }
                            }else Column(verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                                projectShortcuts.forEach {ProjectShortcut(it,Modifier.fillMaxWidth(),::pick)}
                            }
                        }
                    }else projectShortcuts.forEach {item->
                        if(matches(item.actionTitle(),item.command) || matches(item.name,item.prompt))
                            ChatActionRow(item.actionIcon(),item.actionTitle(),item.command){pick(item.command)}
                    }
                    ChatActionGroup(grouped,"对话与审查"){
                        if(!grouped && c.codex && matches("Android 调试","/phone-use"))ChatActionRow("device","phone-use 调试","观察或操作已连接的调试应用"){pick("/phone-use")}
                        if(c.allowsQuestions && matches("澄清需求","/clarify"))ChatActionRow("chat","澄清需求","让助手提问，确认本轮范围"){pick("/clarify")}
                        if(matches("对话状态","/status"))ChatActionRow("info","对话状态","/status"){consumeTrigger();close();c.command("/status")}
                        if(matches("只读计划","/plan"))ChatActionRow("book","只读计划","/plan"){consumeTrigger();close();c.command("/plan")}
                        if(c.codex && c.resumable && matches("压缩上下文","/compact"))ChatActionRow("compact","压缩上下文","/compact"){pick("/compact")}
                        if(c.reviewable && matches("审查未提交修改","/review"))ChatActionRow("diff","审查未提交修改","/review"){pick("/review")}
                        if(c.reviewable && matches("仅审查暂存区","/review --staged"))ChatActionRow("diff","仅审查暂存区","/review --staged"){pick("/review --staged")}
                        if(c.reviewable && matches("仅审查未暂存修改","/review --unstaged"))ChatActionRow("diff","仅审查未暂存修改","/review --unstaged"){pick("/review --unstaged")}
                        if(c.reviewable && matches("审查指定提交","/review"))ChatActionRow("graph","审查指定提交",opensPage=true){page="审查指定提交"}
                    }
                    ChatActionGroup(grouped,"其他项目工具"){
                        otherChatSkills.filter {matches(it.name,it.command)}.forEach {item->
                            ChatActionRow(item.icon,item.name,item.command){pick(item.command)}
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun AgentQuestionSheet(open:Boolean,prompt:AgentQuestion,close:()->Unit) {
    var response by remember(prompt) { mutableStateOf("") }
    top.yukonga.miuix.kmp.window.WindowBottomSheet(show=open,title="回答问题",onDismissRequest=close) {
        Column(Modifier.fillMaxWidth().heightIn(max=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp*.65f)
            .imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal=WorkbenchGutter),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)) {
            Text(prompt.title,style=MiuixTheme.textStyles.body1)
            prompt.choices.forEach { choice ->
                ChatActionRow(if(response==choice)"check" else "chat",choice){response=choice}
            }
            SpeechInput(response,{response=it},Modifier.fillMaxWidth(),label="你的回答",limit=2000,active=open,owner=prompt)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                WorkbenchButton({prompt.answer.complete(null)}) {Text("跳过")}
                WorkbenchButton({prompt.answer.complete(response.trim())},enabled=response.isNotBlank(),
                    emphasis=WorkbenchEmphasis.Secondary) {Text("提交回答")}
            }
        }
    }
}

@Composable internal fun EffortPicker(c:ChatControls,enabled:Boolean,compact:Boolean=false) {
    if(!c.codex || c.levels.isEmpty())return
    var show by remember { mutableStateOf(false) }
    Box {
        if(compact)ActionIcon("effort","推理强度，当前"+effortLabel(c.effort),enabled){show=true}
        else WorkbenchButton({show=true},enabled=enabled,modifier=Modifier.semantics {
            contentDescription="推理强度，当前"+effortLabel(c.effort)
        }) {
            Text("推理 · "+effortLabel(c.effort),maxLines=1)
            Glyph("down",14)
        }
        WorkbenchMenu(show,{show=false},(listOf("")+c.levels).distinct().map { level ->
            WorkbenchChoice(effortLabel(level),selected=level==c.effort.orEmpty()){c.chooseEffort(level)}
        })
    }
}
