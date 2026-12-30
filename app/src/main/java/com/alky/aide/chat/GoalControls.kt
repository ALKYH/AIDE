package com.alky.aide

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent

internal class GoalControls(
    val objective:String,val progress:String,val state:String,
    val save:(String,Long?)->Unit,val resume:()->Unit,val pause:()->Unit,
    val complete:()->Unit,val clear:()->Unit,
    val paused:Boolean=false,val completed:Boolean=false,val detail:String="",val tokenBudget:Long?=null,
    val exhausted:Boolean=false
)

private enum class GoalPage { Overview, Edit, Clear }

@Composable internal fun GoalBar(goal:GoalControls,busy:Boolean,hasDraft:Boolean,offline:Boolean){
    val active=LocalPanelActive.current
    val thread=LocalTimeline.current?.data?.thread
    val touch=LocalTouch.current
    val colors=MaterialTheme.colorScheme
    val empty=goal.objective.isBlank()
    var page by remember(thread,active){mutableStateOf<GoalPage?>(null)}
    val dismissInput=rememberDismissChatInput()
    val open by rememberUpdatedState<()->Unit>({
        if(active && (!empty || !busy)){
            dismissInput()
            touch?.play(TouchCue.Open)
            page=if(empty)GoalPage.Edit else GoalPage.Overview
        }
    })
    AidePanel(Modifier.fillMaxWidth()){
        Row(Modifier.fillMaxWidth().padding(end=6.dp),verticalAlignment=Alignment.CenterVertically){
            BasicComponent(modifier=Modifier.weight(1f).heightIn(min=52.dp).semantics {
                contentDescription=if(empty)uiString(R.string.chat_goal_set_access) else uiString(R.string.chat_goal_progress)
            },enabled=!empty || !busy,
                insideMargin=PaddingValues(horizontal=12.dp,vertical=7.dp),role=Role.Button,onClick={open()},
                startAction={Box(Modifier.padding(end=10.dp)){
                    ChatSwap(when {goal.completed->"check";goal.paused->"pause";else->"skill"}){icon->
                        Glyph(icon,19,tint=colors.primary)
                    }
                }},
                endActions={Glyph("right",15,tint=colors.onSurfaceVariant)}){
                Column(Modifier.padding(end=4.dp)){
                    ChatSwap(if(empty)uiString(R.string.chat_goal_set) else uiString(R.string.chat_goal_state, chatLabel(goal.state))){title->
                        Text(title,style=chatLabel(),color=colors.primary,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    Text(if(empty)uiString(R.string.chat_goal_first_message) else goal.objective,
                        style=chatBody().copy(fontWeight=FontWeight.Medium),color=colors.onSurface,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
            AnimatedVisibility(!empty && !busy && (!hasDraft || goal.exhausted)){
                WorkbenchButton({
                    if(active && !busy && !empty){
                        if(goal.exhausted){dismissInput();page=GoalPage.Edit}
                        else if(!hasDraft)goal.resume()
                    }
                },enabled=!busy && (!hasDraft || goal.exhausted)){
                    if(!goal.exhausted){Glyph("play",14);Spacer(Modifier.width(4.dp))}
                    Text(if(goal.exhausted)uiString(R.string.chat_goal_budget_adjust) else uiString(R.string.chat_continue),style=chatLabel())
                }
            }
        }
    }
    DialogRequest(page){shown->
        GoalWindow(goal,shown,busy || !active,hasDraft,offline){page=it}
    }
}

@Composable private fun GoalWindow(goal:GoalControls,page:GoalPage,busy:Boolean,hasDraft:Boolean,offline:Boolean,
    navigate:(GoalPage?)->Unit){
    val empty=goal.objective.isBlank()
    val editing=page==GoalPage.Edit
    val clearing=page==GoalPage.Clear
    val enabled=!busy && LocalDialogVisibility.current?.visible!=false
    var text by remember(goal.objective){mutableStateOf(goal.objective)}
    var budget by remember(goal.tokenBudget){mutableStateOf(goal.tokenBudget?.toString().orEmpty())}
    val value=text.trim()
    val tooLong=value.codePointCount(0,value.length)>4000
    val limit=budget.toLongOrNull()
    val invalid=budget.isNotEmpty() && (limit==null || limit !in 1L..maxGoalBudget || !budget.all {it in '0'..'9'})
    fun back(){
        if(editing){
            text=goal.objective
            budget=goal.tokenBudget?.toString().orEmpty()
        }
        navigate(if(page==GoalPage.Overview || empty)null else GoalPage.Overview)
    }
    fun confirm(action:()->Unit){
        if(!enabled)return
        navigate(null)
        action()
    }
    WorkspaceDialog({back()},when(page){
        GoalPage.Edit->if(empty)uiString(R.string.chat_goal_set) else uiString(R.string.chat_goal_edit)
        GoalPage.Overview->uiString(R.string.chat_goal_current)
        GoalPage.Clear->uiString(R.string.chat_goal_clear_title)
    },text={
        PanelSwap(page,Modifier.fillMaxWidth(),direction={_,next->if(next==GoalPage.Overview)-1 else 1}){shown->
            val colors=MaterialTheme.colorScheme
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                when(shown){
                    GoalPage.Clear->Text(uiString(R.string.chat_goal_clear_hint),style=chatBody())
                    GoalPage.Edit->{
                        AideInput(text,{text=it},Modifier.semantics {contentDescription=uiString(R.string.chat_goal_criteria)},
                            label=uiString(R.string.chat_goal_criteria),maxLines=5,enabled=enabled)
                        PanelExpansion(tooLong){Text(uiString(R.string.chat_goal_limit),style=chatLabel(),color=colors.error)}
                        AideInput(budget,{budget=it.trim()},Modifier.semantics {contentDescription=uiString(R.string.chat_goal_budget)},
                            label=uiString(R.string.chat_goal_budget_optional),enabled=enabled,
                            keyboardType=KeyboardType.Number,clearable=true)
                        Text(when {
                            invalid->uiString(R.string.chat_goal_limit_range)
                            !empty && value!=goal.objective->uiString(R.string.chat_goal_reset)
                            !empty->uiString(R.string.chat_goal_update_budget)
                            offline->uiString(R.string.chat_goal_offline)
                            else->uiString(R.string.chat_goal_continue_hint)
                        },
                            style=chatLabel(),color=if(invalid)colors.error else colors.onSurfaceVariant)
                    }
                    GoalPage.Overview->{
                        Text(listOf(chatLabel(goal.state),goal.detail).filter {it.isNotBlank()}.joinToString(" · "),
                            color=colors.primary,style=chatLabel())
                        Text(goal.objective,style=chatBody().copy(fontWeight=FontWeight.Medium))
                        if(goal.detail.isBlank())goal.tokenBudget?.let {Text(uiString(R.string.chat_budget_used, it),style=chatLabel(),color=colors.onSurfaceVariant)}
                        ChatSlot(goal.progress.takeIf {it.isNotBlank()}){progress->
                            Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                Text(uiString(R.string.chat_goal_latest),style=chatLabel(),color=colors.primary)
                                Text(progress,style=chatBody())
                            }
                        }
                        if(busy)Text(uiString(R.string.chat_goal_pause_hint),style=chatLabel(),color=colors.onSurfaceVariant)
                        else {
                            if(hasDraft)Text(uiString(R.string.chat_goal_handle_draft),style=chatLabel(),color=colors.onSurfaceVariant)
                            else if(offline)Text(uiString(R.string.chat_goal_offline),
                                style=chatLabel(),color=colors.onSurfaceVariant)
                            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                                WorkbenchButton({navigate(GoalPage.Edit)},enabled=enabled){Text(uiString(R.string.chat_goal_edit))}
                                if(!goal.paused && !goal.completed)
                                    WorkbenchButton({confirm(goal.pause)},enabled=enabled){Text(uiString(R.string.chat_pause))}
                                if(!goal.completed)
                                    WorkbenchButton({confirm(goal.complete)},enabled=enabled){Text(uiString(R.string.chat_goal_mark_complete))}
                                ActionIcon("trash",uiString(R.string.chat_goal_clear),enabled){navigate(GoalPage.Clear)}
                            }
                        }
                    }
                }
            }
        }
    },confirmButton={
        when {
            editing->WorkbenchButton({if(!tooLong && !invalid && value.isNotEmpty())confirm {goal.save(value,limit)}},
                enabled=enabled && !tooLong && !invalid && value.isNotEmpty()){Text(uiString(R.string.chat_goal_save))}
            clearing->WorkbenchButton({confirm(goal.clear)},enabled=enabled){Text(uiString(R.string.chat_clear))}
            !busy && goal.exhausted->WorkbenchButton({navigate(GoalPage.Edit)},enabled=enabled){Text(uiString(R.string.chat_goal_budget_adjust))}
            !busy && !hasDraft->WorkbenchButton({confirm(goal.resume)},enabled=enabled){Text(uiString(R.string.chat_goal_resume))}
            else->Unit
        }
    },dismissButton={WorkbenchButton({back()}){Text(if(editing || clearing)uiString(R.string.chat_cancel) else uiString(R.string.chat_close))}})
}

/** Keep the composer draft intact when compression is requested from a panel. */
@Composable internal fun rememberCompactAction(action:(()->Unit)?,accept:()->Unit):()->Unit{
    val timeline=LocalTimeline.current
    val available=action!=null && timeline?.busy!=true && LocalPanelActive.current
    var open by remember(timeline?.data?.thread,available){mutableStateOf(false)}
    DialogWhen(open){
        WorkspaceDialog({open=false},uiString(R.string.chat_compact_title),text={
            Text(uiString(R.string.chat_compact_notice),
                Modifier.verticalScroll(rememberScrollState()),style=chatBody())
        },confirmButton={
            WorkbenchButton({
                if(open && available){
                    open=false
                    accept()
                    action()
                }
            },enabled=open && available){Text(uiString(R.string.chat_compact_action))}
        },dismissButton={WorkbenchButton({open=false}){Text(uiString(R.string.chat_cancel))}})
    }
    return {if(available)open=true}
}
