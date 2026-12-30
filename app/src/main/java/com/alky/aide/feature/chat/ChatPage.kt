package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ColumnScope.ChatPage(transcript:String,input:String,edit:(String)->Unit,send:()->Unit,busy:Boolean,building:Boolean,
    model:String,models:List<String>,chooseModel:(String)->Unit,modelForm:@Composable ()->Unit,
    showTools:Boolean,installer:(()->Unit)?,contextPath:String="",clearContext:()->Unit={},
    mode:AgentMode,chooseMode:(AgentMode)->Unit,goal:String,continueGoal:()->Unit,finishGoal:()->Unit,stop:(()->Unit)?) {
    var sheetOpen by rememberSaveable {mutableStateOf(false)}
    val c=LocalChatControls.current
    val guide=c?.schemeGuide
    val skill=if(guide!=null)null else (c?.skills ?: studioSkills).activeShortcut(input)
    var actionsOpen by rememberSaveable {mutableStateOf(false)}
    if(c!=null)ChatProgress(c,main=true)
    val goals=c?.goals
    ChatSlot(goals?.takeIf {mode==AgentMode.GOAL && guide==null}){current->
        GoalBar(current,busy || building || c?.preparingFiles==true,
            input.isNotBlank() || contextPath.isNotBlank() || !c?.attachments.isNullOrEmpty() ||
                !c?.deviceFiles.isNullOrEmpty() || c?.folder!=null,offline=model==offlineModel)
    }
    ChatSlot(goal.takeIf {goals==null && mode==AgentMode.GOAL && it.isNotEmpty()}){title->
        Row(verticalAlignment=Alignment.CenterVertically) {
            ChatSwap(title,Modifier.weight(1f)){text->
                Text(text,maxLines=2,style=MaterialTheme.typography.bodyMedium)
            }
            WorkbenchButton(continueGoal,enabled=!busy){Text(uiString(R.string.chat_continue))}
            WorkbenchButton(finishGoal,enabled=!busy){Text(uiString(R.string.chat_finish))}
        }
    }
    val asking=c?.question!=null && c.openQuestion!=null
    val inputEvents=rememberChatInputEvents()
    val fill=remember(LocalTimeline.current?.data?.thread){PromptFill()}
    val pick=rememberPromptPicker(fill,edit)
    var folded by rememberSaveable(LocalTimeline.current?.data?.thread,asking,transcript.isBlank()){mutableStateOf(false)}
    LaunchedEffect(guide?.title){if(guide!=null)folded=false}
    val active=LocalPanelActive.current
    val signal=when{
        !active->ChatSignal.Idle
        c!=null && c.signal!=ChatSignal.Idle->c.signal
        busy || building -> ChatSignal.Running
        else -> ChatSignal.Idle
    }
    ChatStack(transcript.isNotBlank() && !asking,history={area,inset,scene->
        val empty=transcript.isBlank()
        androidx.compose.animation.AnimatedVisibility(!empty,modifier=area,enter=fadeIn(tween(145)),exit=fadeOut(tween(115))){
            val previous=remember {mutableStateOf(transcript)}
            if(!empty)SideEffect {previous.value=transcript}
            Conversation(if(empty)previous.value else transcript,showTools,
                modifier=if(empty)Modifier.fillMaxSize().blockExitingPanel() else Modifier.fillMaxSize(),
                bottomInset=inset,scene=scene,inputEvents=inputEvents,onFold={folded=it})
        }
        androidx.compose.animation.AnimatedVisibility(empty,modifier=area,
            enter=fadeIn(tween(210))+scaleIn(panelSpring(),.96f),
            exit=fadeOut(tween(165))+scaleOut(tween(205),.95f)+slideOutVertically(tween(205)){-it/24}){
            Column((if(empty)Modifier else Modifier.blockExitingPanel()).fillMaxSize().padding(bottom=inset).verticalScroll(rememberScrollState()),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                val colors=MaterialTheme.colorScheme
                Spacer(Modifier.height(WorkbenchGap))
                Box(Modifier.size(52.dp).background(colors.primaryContainer,RoundedCornerShape(20.dp)),
                    contentAlignment=Alignment.Center){Glyph(if(guide==null)"skill" else "tiles",26,tint=colors.onPrimaryContainer)}
                Spacer(Modifier.height(18.dp))
                Text(when {guide!=null->uiString(R.string.chat_build_question);c?.sample==true->"Hello World";else->uiString(R.string.chat_question)},style=chatTitle())
                Spacer(Modifier.height(20.dp))
                Column(Modifier.widthIn(max=360.dp).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                    if(guide!=null){
                        Text(uiString(R.string.chat_build_intro),Modifier.fillMaxWidth(),
                            style=chatBody(),textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=colors.onSurfaceVariant)
                    }else {
                        val sample=c?.sample==true
                        val main=when {
                            sample->helloPrompt
                            c?.apk==true->"查看发布配置"
                            c!=null && c.skills.none {it.command=="/overview"}->null
                            else->overviewPrompt
                        }
                        if(sample)Text(uiString(R.string.chat_hello_hint),Modifier.fillMaxWidth(),
                            style=chatLabel(),color=colors.onSurfaceVariant,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                        if(main!=null)WorkbenchButton({pick(chatLabel(main))},Modifier.fillMaxWidth(),emphasis=WorkbenchEmphasis.Secondary){
                            Glyph(if(sample)"check" else "files",18);Spacer(Modifier.width(WorkbenchGap));Text(chatLabel(main),style=chatBody(),maxLines=2)
                        }
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                            WorkbenchButton({pick(if(sample)chatLabel(overviewPrompt) else "/status")},Modifier.weight(1f),emphasis=WorkbenchEmphasis.Secondary){
                                Glyph(if(sample)"files" else "info",16);Spacer(Modifier.width(6.dp));Text(if(sample)uiString(R.string.chat_overview) else uiString(R.string.chat_status),style=chatLabel())
                            }
                            ChatSwap(c?.allowsQuestions==true,Modifier.weight(1f)){questions->
                                if(questions)WorkbenchButton({pick("/clarify ")},Modifier.fillMaxWidth(),emphasis=WorkbenchEmphasis.Secondary){
                                    Glyph("chat",16);Spacer(Modifier.width(6.dp));Text(uiString(R.string.chat_clarify),style=chatLabel())
                                }else WorkbenchButton({pick(uiString(if(c?.apk==true)R.string.chat_request_artifacts else R.string.chat_request_capabilities))},Modifier.fillMaxWidth(),emphasis=WorkbenchEmphasis.Secondary){
                                    Glyph("tools",16);Spacer(Modifier.width(6.dp));Text(if(c?.apk==true)uiString(R.string.chat_artifacts) else uiString(R.string.chat_capabilities),style=chatLabel())
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(WorkbenchGap))
            }
        }
    }) {layer,origin->
        ChatSwap(c?.question?.takeIf {asking},Modifier.fillMaxWidth(),Alignment.BottomCenter){question->
            if(question!=null){
                QuestionDock(question,{c?.openQuestion?.invoke()},stop)
            }else Column(Modifier.fillMaxWidth()){
                ChatSlot(installer){install->WorkbenchButton(install){Glyph("release",16);Text("  "+uiString(R.string.chat_install_again))}}
                PromptDock { ComposerSurface(signal,layer,origin,folded=folded){
                    val draft=rememberSpeechDraft(input,{folded=false;if(it!=input)inputEvents.tryEmit(Unit);edit(it)})
                    FoldingComposer(folded,input,{folded=false},extras={
                        ChatSlot(guide){task->
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                Box(Modifier.weight(1f)){
                                    if(busy)Text(task.title,style=chatLabel(),maxLines=1)
                                    else ChatChip("tiles",task.title,uiString(R.string.chat_exit_guide),remove=task.close)
                                }
                                androidx.compose.animation.AnimatedVisibility(!busy && input.isBlank() && c?.attachments.isNullOrEmpty() && c?.deviceFiles.isNullOrEmpty()){
                                    WorkbenchButton(task.start,emphasis=WorkbenchEmphasis.Secondary){
                                        Text(uiString(R.string.chat_start_guide),style=chatLabel())
                                    }
                                }
                            }
                        }
                        ChatSlot(contextPath.takeIf {it.isNotEmpty()}){path->
                            ChatSwap(path){file->ChatChip("file",file.substringAfterLast('/'),uiString(R.string.chat_remove_file, file),remove=clearContext)}
                        }
                        if(c!=null){
                            ChatAttachments(c)
                            ChatActionSuggestions(c,if(busy)"" else input,pick,168.dp,sessionActions=true)
                        }
                        ChatSlot(skill){entry->
                            ChatSwap(entry){action->
                                val title=if(action.custom)action.name else chatLabel(action.name)
                                ChatChip(action.icon,title,uiString(R.string.chat_remove, title)){edit(action.removeFrom(input))}}
                        }
                        PanelExpansion(c?.reviewable==true && input.substringBefore('\n').substringBefore(' ')=="/review"){
                            Text(uiString(R.string.chat_review_focus),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },field={modifier->
                        ChatDraftField(draft,uiString(R.string.chat_message),when {
                            c?.steer!=null->uiString(R.string.chat_steer)
                            busy->uiString(R.string.chat_next_draft)
                            guide!=null->uiString(R.string.chat_describe_scheme)
                            mode==AgentMode.GOAL && goals?.objective?.isBlank()==true->uiString(R.string.chat_describe_goal)
                            else->uiString(R.string.chat_message_hint)
                        },
                            5,modifier.onFocusChanged {if(it.isFocused)inputEvents.tryEmit(Unit)},folded,fill)
                    },tools={
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(2.dp)){
                            AnimatedVisibility(c!=null){ActionIcon("plus",uiString(R.string.chat_context_open),!busy && c!=null){actionsOpen=true}}
                            ExecutionModePicker(mode,chooseMode,busy)
                            AnimatedVisibility(!busy || input.isBlank()){
                                ChatModelPicker(model,models,chooseModel,busy){sheetOpen=true}
                            }
                        }
                    },submit={
                        ChatDictation(draft,LocalTimeline.current?.data?.thread,active){
                            ChatSubmitActions(input,busy,c?.steer,stop,uiString(R.string.chat_send),send)
                        }
                    })
                }}
            }
        }
    }
    if(active){
        if(c!=null)ChatActionSheet(actionsOpen,c,input,pick,sessionActions=true){actionsOpen=false}
        ModelSheet(sheetOpen,{sheetOpen=false},modelForm)
    }
}

@Composable internal fun ModelSheet(open:Boolean,close:()->Unit,modelForm:@Composable ()->Unit){
    top.yukonga.miuix.kmp.window.WindowBottomSheet(show=open,title=uiString(R.string.chat_models),
        onDismissRequest=close,insideMargin=androidx.compose.ui.unit.DpSize(WorkbenchGutter,WorkbenchGap)){
        Column(Modifier.fillMaxWidth()
            .padding(bottom=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
            .verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            MiuixPanelStyle {modelForm()}
        }
    }
}
