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
                contentDescription=if(empty)"设置对话目标" else "查看目标进度"
            },enabled=!empty || !busy,
                insideMargin=PaddingValues(horizontal=12.dp,vertical=7.dp),role=Role.Button,onClick={open()},
                startAction={Box(Modifier.padding(end=10.dp)){
                    ChatSwap(when {goal.completed->"check";goal.paused->"pause";else->"skill"}){icon->
                        Glyph(icon,19,tint=colors.primary)
                    }
                }},
                endActions={Glyph("right",15,tint=colors.onSurfaceVariant)}){
                Column(Modifier.padding(end=4.dp)){
                    ChatSwap(if(empty)"设置目标" else "目标 · "+goal.state){title->
                        Text(title,style=chatLabel(),color=colors.primary,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    Text(if(empty)"也可直接发送第一条消息作为目标" else goal.objective,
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
                    Text(if(goal.exhausted)"调整预算" else "继续",style=chatLabel())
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
        GoalPage.Edit->if(empty)"设置目标" else "编辑目标"
        GoalPage.Overview->"当前目标"
        GoalPage.Clear->"清除当前目标？"
    },text={
        PanelSwap(page,Modifier.fillMaxWidth(),direction={_,next->if(next==GoalPage.Overview)-1 else 1}){shown->
            val colors=MaterialTheme.colorScheme
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                when(shown){
                    GoalPage.Clear->Text("将移除这个目标和进度，保留对话记录及已修改的文件。",style=chatBody())
                    GoalPage.Edit->{
                        AideInput(text,{text=it},Modifier.semantics {contentDescription="目标与验收条件"},
                            label="目标与验收条件",maxLines=5,enabled=enabled)
                        PanelExpansion(tooLong){Text("目标最多 4,000 个字符",style=chatLabel(),color=colors.error)}
                        AideInput(budget,{budget=it.trim()},Modifier.semantics {contentDescription="Token 预算"},
                            label="Token 预算（可选）",enabled=enabled,
                            keyboardType=KeyboardType.Number,clearable=true)
                        Text(when {
                            invalid->"请输入 1 至 1,000,000,000 之间的整数"
                            !empty && value!=goal.objective->"修改目标后会重新记录进度和用量，原对话保留。"
                            !empty->"调整预算会保留已用额度。留空可移除预算。"
                            offline->"本地助手只回顾已保存的进度。选择在线模型后可继续执行。"
                            else->"保存后点「继续」执行。预算留空时不设目标用量上限。"
                        },
                            style=chatLabel(),color=if(invalid)colors.error else colors.onSurfaceVariant)
                    }
                    GoalPage.Overview->{
                        Text(listOf(goal.state,goal.detail).filter {it.isNotBlank()}.joinToString(" · "),
                            color=colors.primary,style=chatLabel())
                        Text(goal.objective,style=chatBody().copy(fontWeight=FontWeight.Medium))
                        if(goal.detail.isBlank())goal.tokenBudget?.let {Text("Token 预算 · $it",style=chatLabel(),color=colors.onSurfaceVariant)}
                        ChatSlot(goal.progress.takeIf {it.isNotBlank()}){progress->
                            Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                Text("最新进度",style=chatLabel(),color=colors.primary)
                                Text(progress,style=chatBody())
                            }
                        }
                        if(busy)Text("执行期间可用输入框的停止键暂停。",style=chatLabel(),color=colors.onSurfaceVariant)
                        else {
                            if(hasDraft)Text("请先处理输入框中的草稿和附件，再继续目标。",style=chatLabel(),color=colors.onSurfaceVariant)
                            else if(offline)Text("本地助手只回顾已保存的进度。选择在线模型后可继续执行。",
                                style=chatLabel(),color=colors.onSurfaceVariant)
                            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                                WorkbenchButton({navigate(GoalPage.Edit)},enabled=enabled){Text("编辑目标")}
                                if(!goal.paused && !goal.completed)
                                    WorkbenchButton({confirm(goal.pause)},enabled=enabled){Text("暂停")}
                                if(!goal.completed)
                                    WorkbenchButton({confirm(goal.complete)},enabled=enabled){Text("标为完成")}
                                ActionIcon("trash","清除目标",enabled){navigate(GoalPage.Clear)}
                            }
                        }
                    }
                }
            }
        }
    },confirmButton={
        when {
            editing->WorkbenchButton({if(!tooLong && !invalid && value.isNotEmpty())confirm {goal.save(value,limit)}},
                enabled=enabled && !tooLong && !invalid && value.isNotEmpty()){Text("保存目标")}
            clearing->WorkbenchButton({confirm(goal.clear)},enabled=enabled){Text("清除")}
            !busy && goal.exhausted->WorkbenchButton({navigate(GoalPage.Edit)},enabled=enabled){Text("调整预算")}
            !busy && !hasDraft->WorkbenchButton({confirm(goal.resume)},enabled=enabled){Text("继续目标")}
            else->Unit
        }
    },dismissButton={WorkbenchButton({back()}){Text(if(editing || clearing)"取消" else "关闭")}})
}

/** Keep the composer draft intact when compression is requested from a panel. */
@Composable internal fun rememberCompactAction(action:(()->Unit)?,accept:()->Unit):()->Unit{
    val timeline=LocalTimeline.current
    val available=action!=null && timeline?.busy!=true && LocalPanelActive.current
    var open by remember(timeline?.data?.thread,available){mutableStateOf(false)}
    DialogWhen(open){
        WorkspaceDialog({open=false},"压缩上下文？",text={
            Text("后续请求将使用精简后的上下文，原始消息仍保留在当前对话。生成摘要可能消耗模型额度。",
                Modifier.verticalScroll(rememberScrollState()),style=chatBody())
        },confirmButton={
            WorkbenchButton({
                if(open && available){
                    open=false
                    accept()
                    action()
                }
            },enabled=open && available){Text("压缩")}
        },dismissButton={WorkbenchButton({open=false}){Text("取消")}})
    }
    return {if(available)open=true}
}
