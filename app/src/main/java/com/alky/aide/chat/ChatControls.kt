package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal class ChatControls(
    val attachments: List<ChatAttachment>, val remove: (ChatAttachment)->Unit,
    val attach: (String)->Unit, val selection:(()->Unit)?, val currentPath: String, val files: ()->List<String>,
    val codex: Boolean, val resumable: Boolean, val reviewable: Boolean,
    val phase: String, val plan: List<String>, val usage: ContextUsage?,
    val steer: (() -> Unit)?, val stop: (() -> Unit)?, val command:(String)->Unit,
    val commits: ()->List<GitNode>, val levels:List<String>, val effort:String?, val chooseEffort:(String)->Unit, val openQuestion:(()->Unit)?,
    val deviceFiles:List<DeviceChatFile>, val removeDevice:(DeviceChatFile)->Unit,val pickDevice:()->Unit,val preparingFiles:Boolean,
    val question:AgentQuestion?=null,val allowsQuestions:Boolean=codex,val signal:ChatSignal=ChatSignal.Idle,
    val schemeGuide:SchemeGuide?=null,val viewScheme:((String)->Unit)?=null,
    val sample:Boolean=false,val apk:Boolean=false,val skills:List<StudioSkill> = studioSkills,
    val global:Boolean=false,val folder:DeviceChatFolder?=null,val pickFolder:()->Unit={},val removeFolder:()->Unit={},
    val selectWorkspace:(()->Unit)?=null
)
internal val LocalChatControls = compositionLocalOf<ChatControls?> { null }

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
    val hasFiles=c!=null && (c.deviceFiles.isNotEmpty() || c.attachments.isNotEmpty() || c.folder!=null)
    val ready=(input.isNotBlank() || hasFiles) && c?.preparingFiles!=true
    val queue=LocalPromptActions.current
    val holding=holdingQueueButton()
    val running=stop!=null || holding
    // Grow towards the draft, keeping the stop target stationary.
    val steering=running && steer!=null && !hasFiles && input.isNotBlank()
    val queuing=running && queue!=null && (ready || holding)
    val pop=remember {expandHorizontally(tween(225),expandFrom=Alignment.End)+fadeIn(tween(160))+scaleIn(tween(220),initialScale=.84f)}
    val fold=remember {shrinkHorizontally(tween(180),shrinkTowards=Alignment.End)+fadeOut(tween(115))+scaleOut(tween(170),targetScale=.86f)}
    Row(verticalAlignment=Alignment.CenterVertically){
        AnimatedVisibility(steering,enter=pop,exit=fold){
            ActionIcon("steer","补充本轮要求",steering){dismissInput();steer?.invoke()}
        }
        AnimatedVisibility(queuing,enter=pop,exit=fold){
            Box(Modifier.size(56.dp),contentAlignment=Alignment.Center){
                QueueSendButton("排队发送",ready && queuing,true,submit)
            }
        }
    }
    ContextRing(c?.usage,hint=running || !ready || queue==null){
        ChatSwap(running,align=Alignment.Center){stopping->
            if(stopping)WorkbenchIcon("stop","停止",stop!=null,click={stop?.invoke()})
            else QueueSendButton(sendLabel,ready && !running && (!busy || queue!=null),busy,submit)
        }
    }
}

@Composable internal fun ChatProgress(c:ChatControls,main:Boolean=false){
    val answering=c.question!=null && main
    var lastPhase by remember {mutableStateOf("")}
    if(c.phase.isNotBlank())SideEffect {lastPhase=c.phase}
    PanelExpansion(!answering && c.phase.isNotBlank()){
        val phase=c.phase.ifBlank {lastPhase}
        androidx.compose.animation.Crossfade(phase,animationSpec=androidx.compose.animation.core.tween(155),label="执行阶段"){text->
            Text(text,Modifier.fillMaxWidth().padding(horizontal=if(main)2.dp else 10.dp,vertical=4.dp),
                maxLines=1,overflow=TextOverflow.Ellipsis,style=chatLabel(),color=MiuixTheme.colorScheme.primary)
        }
    }
    ChatSlot(c.openQuestion?.takeUnless {answering}){open->
        WorkbenchButton(open,emphasis=WorkbenchEmphasis.Secondary){Text("回答问题")}
    }
    val live=!answering && c.plan.isNotEmpty() && LocalTimeline.current?.busy==true
    var lastPlan by remember {mutableStateOf(emptyList<String>())}
    if(live)SideEffect {lastPlan=c.plan}
    PanelExpansion(live){ChatPlan(if(live)c.plan else lastPlan,live=true)}
}

@Composable internal fun ChatActionRow(icon:String,title:String,summary:String="",opensPage:Boolean=false,
    change:TurnChange?=null,click:()->Unit){
    BasicComponent(title=title,summary=summary.ifBlank {null},onClick=click,role=Role.Button,
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),
        insideMargin=PaddingValues(horizontal=14.dp,vertical=8.dp),
        startAction={Box(Modifier.padding(end=12.dp)){ChatSwap(icon,align=Alignment.Center){name->
            Glyph(name,20,tint=if(name=="check")MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface)
        }}},
        endActions={
            if(change!=null)ChatSwap(change.added to change.deleted){(added,deleted)->LineCounts(added,deleted)}
            if(opensPage)Glyph("right",16,tint=MiuixTheme.colorScheme.onSurfaceVariantSummary)
        })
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
        if(compact)ChatSwap(effortLabel(c.effort),align=Alignment.Center){label->
            ActionIcon("effort","推理强度，当前"+label,enabled){show=true}
        }
        else WorkbenchButton({show=true},enabled=enabled,modifier=Modifier.semantics {
            contentDescription="推理强度，当前"+effortLabel(c.effort)
        }) {
            ChatSwap(effortLabel(c.effort)){label->Text("推理 · "+label,maxLines=1)}
            Glyph("down",14)
        }
        EffortMenu(c,show){show=false}
    }
}

@Composable internal fun EffortMenu(c:ChatControls,show:Boolean,dismiss:()->Unit){
    WorkbenchMenu(show,dismiss,(listOf("")+c.levels).distinct().map {level->
        WorkbenchChoice(effortLabel(level),selected=level==c.effort.orEmpty()){c.chooseEffort(level)}
    })
}
