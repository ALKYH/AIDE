package com.alky.aide

import com.alky.aide.engine.FlowKind
import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.cardCount

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

// A branch is identified by its parent, never its position. Editing a node or
// moving an enclosing group therefore preserves the identity of every child.
private data class Branch(val owner:String?=null,val otherwise:Boolean=false)
private sealed interface StepAction {
    data class Edit(val node:FlowNode,val appendTo:Branch?=null):StepAction
    data class Remove(val node:FlowNode):StepAction
    data class Move(val node:FlowNode,val from:Branch):StepAction
}

private val FlowKind.label get()=when(this){
    FlowKind.Prompt -> uiString(R.string.work_card)
    FlowKind.Condition -> uiString(R.string.work_condition)
    FlowKind.Loop -> uiString(R.string.work_loop)
}
internal fun stepChoices(nesting:Boolean=true,choose:(FlowKind)->Unit)=buildList {
    add(WorkbenchChoice(uiString(R.string.work_card)){choose(FlowKind.Prompt)})
    if(nesting)add(WorkbenchChoice(uiString(R.string.work_condition)){choose(FlowKind.Condition)})
}
private val FlowNode.caption get()=title.ifBlank {kind.label}
private val FlowNode.preview get()=when(kind){
    FlowKind.Prompt -> prompt
    FlowKind.Loop -> uiString(R.string.work_repeat_cards, repeat, yes.size)
    FlowKind.Condition -> when(rule){
        "contains" -> uiString(R.string.work_previous_reply_contains, match)
        "notContains" -> uiString(R.string.work_previous_reply_excludes, match)
        else -> prompt
    }
}

private fun List<FlowNode>.updateStep(id:String,transform:(FlowNode)->FlowNode?):List<FlowNode> = mapNotNull { node ->
    when {
        node.id==id -> transform(node)
        node.kind==FlowKind.Prompt -> node
        else -> node.copy(yes=node.yes.updateStep(id,transform),no=node.no.updateStep(id,transform))
    }
}

private fun List<FlowNode>.updateBranch(branch:Branch,change:(List<FlowNode>)->List<FlowNode>):List<FlowNode> =
    if(branch.owner==null)change(this) else updateStep(branch.owner){node->
        if(branch.otherwise)node.copy(no=change(node.no)) else node.copy(yes=change(node.yes))
    }

private fun FlowNode.levels():Int=if(kind==FlowKind.Prompt)1
    else 1+maxOf(yes.maxOfOrNull {it.levels()} ?: 1,no.maxOfOrNull {it.levels()} ?: 1)

private fun destinations(nodes:List<FlowNode>,move:StepAction.Move):List<Pair<Branch,String>> = buildList {
    val maxDepth=6-move.node.levels()
    fun visit(items:List<FlowNode>,depth:Int,path:String){
        if(depth>maxDepth)return
        items.forEachIndexed {index,node->
            if(node.id==move.node.id || node.kind==FlowKind.Prompt)return@forEachIndexed
            val number=path+(index+1)
            val title="$number  ${node.caption}"
            add(Branch(node.id) to if(node.kind==FlowKind.Loop)uiString(R.string.work_loop_destination, title) else uiString(R.string.work_then, title))
            visit(node.yes,depth+1,if(node.kind==FlowKind.Condition)"${number}A." else "$number.")
            if(node.kind==FlowKind.Condition){
                add(Branch(node.id,true) to uiString(R.string.work_else, title))
                visit(node.no,depth+1,"${number}B.")
            }
        }
    }
    add(Branch() to uiString(R.string.work_main_flow))
    visit(nodes,1,"")
    removeAll {it.first==move.from}
}

private class StepEditor(
    val root:List<FlowNode>,val status:Map<String,Pair<String,String>>,val running:Boolean,val scroll:ScrollState?,
    val canAdd:Boolean,val chat:()->Unit,val request:(StepAction)->Unit,
    val reorder:(Branch,List<FlowNode>)->Unit
){
    fun add(branch:Branch,kind:FlowKind)=request(StepAction.Edit(FlowNode(kind=kind),branch))
}

@Composable internal fun FlowEditor(
    steps:List<FlowNode>,status:Map<String,Pair<String,String>>,running:Boolean,
    onChange:(List<FlowNode>)->Unit,onOpenChat:()->Unit,scroll:ScrollState?,insert:FlowKind?,consumed:()->Unit
){
    var dialog by remember { mutableStateOf<StepAction?>(null) }
    LaunchedEffect(running){if(running)dialog=null}
    val count=remember(steps){steps.cardCount()}
    val editor=StepEditor(steps,status,running,scroll,count<200,onOpenChat,{dialog=it}){branch,items->
        if(!running)onChange(steps.updateBranch(branch){items})
    }
    LaunchedEffect(insert){
        if(insert!=null){
            if(!running && editor.canAdd)editor.add(Branch(),insert)
            consumed()
        }
    }
    Column(Modifier.fillMaxWidth()){
        StepLane(steps,Branch(),1,editor)
        if(count>=200)Text(uiString(R.string.work_limit_200_cards),style=workspaceMeta(),color=MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
    fun finish(next:List<FlowNode>){
        dialog=null
        if(!running)onChange(next)
    }
    DialogRequest(dialog){action->
        val close={dialog=null}
        when(action){
            is StepAction.Edit -> StepDialog(action,close){node->
                finish(if(action.appendTo==null)steps.updateStep(node.id){node}
                    else steps.updateBranch(action.appendTo){it+node})
            }
            is StepAction.Remove -> WorkspaceDialog(close,uiString(R.string.work_delete_card),text={
                val children=action.node.yes.cardCount()+action.node.no.cardCount()
                Text(if(children==0)uiString(R.string.work_delete_card_question, action.node.caption) else uiString(R.string.work_delete_and_all_nested_cards, action.node.caption, children))
            },confirmButton={WorkbenchButton({finish(steps.updateStep(action.node.id){null})}){Text(uiString(R.string.work_delete))}},
                dismissButton={WorkbenchButton(close){Text(uiString(R.string.work_cancel))}})
            is StepAction.Move -> WorkspaceDialog(close,uiString(R.string.work_move_destination),text={
                val options=remember(steps,action){destinations(steps,action)}
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())){
                    if(options.isEmpty())Text(uiString(R.string.work_no_other_branches_drag_the_handle),style=workspaceBody())
                    options.forEach {(branch,label)->
                        SettingsAction(label){
                            finish(steps.updateStep(action.node.id){null}.updateBranch(branch){it+action.node})
                        }
                    }
                }
            },confirmButton={WorkbenchButton(close){Text(uiString(R.string.work_cancel))}})
        }
    }
}

@Composable private fun StepLane(steps:List<FlowNode>,branch:Branch,depth:Int,editor:StepEditor){
    if(steps.isEmpty())return
    val touch=LocalTouch.current
    val motion=remember(steps.map {it.id},editor.running){StepMotion(steps.size,touch)}
    val commit by rememberUpdatedState {from:Int,to:Int->
        editor.reorder(branch,steps.toMutableList().apply {add(to,removeAt(from))})
    }
    StepScroll(motion,editor.scroll)
    val colors=MiuixTheme.colorScheme
    val wire=colors.primary.copy(alpha=.26f)
    Column(Modifier.fillMaxWidth().onGloballyPositioned {motion.bounds=it}){
        steps.forEachIndexed {index,node->key(node.id){
            var expanded by rememberSaveable {mutableStateOf(true)}
            val nested=node.kind!=FlowKind.Prompt
            if(nested){
                val state=editor.status[node.id]?.first
                LaunchedEffect(state){if(state=="running")expanded=true}
            }
            Column(Modifier.fillMaxWidth().stepOffset(motion,index)
                .drawBehind {
                    if(index<steps.lastIndex || (nested && expanded)){
                        val x=27.dp.toPx()
                        drawLine(wire,Offset(x,15.dp.toPx()),Offset(x,size.height),1.5.dp.toPx())
                    }
                }.padding(bottom=10.dp)){
                StepCard(node,index,steps.size,expanded,{expanded=!expanded},branch,editor,motion,commit)
                if(nested)PanelExpansion(expanded){
                    Column(Modifier.fillMaxWidth().padding(start=if(depth<=3)18.dp else 6.dp)){
                        StepBranch(node.yes,Branch(node.id),if(node.kind==FlowKind.Loop)uiString(R.string.work_each_iteration) else uiString(R.string.work_branch_then),depth+1,editor)
                        if(node.kind==FlowKind.Condition)StepBranch(node.no,Branch(node.id,true),uiString(R.string.work_branch_else),depth+1,editor)
                    }
                }
            }
        }}
    }
}

@Composable private fun StepBranch(steps:List<FlowNode>,branch:Branch,label:String,depth:Int,editor:StepEditor){
    var menu by remember(editor.running){mutableStateOf<Boolean?>(null)}
    val colors=MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min=38.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.padding(start=5.dp,end=9.dp).size(8.dp).background(colors.primary,CircleShape))
        Text(label,style=workspaceBody(),color=colors.onSurface)
        Spacer(Modifier.width(8.dp))
        Text(if(steps.isEmpty())uiString(R.string.work_empty) else "${steps.size}",style=workspaceMeta(),color=colors.onSurfaceVariantSummary)
        Spacer(Modifier.weight(1f))
        if(!editor.running && editor.canAdd)Box {
            WorkbenchIcon("plus",uiString(R.string.work_add_to, label),true){menu=true}
            if(menu!=null)WorkbenchMenu(menu==true,{menu=false},stepChoices(depth<6){editor.add(branch,it)},alignEnd=true)
        }
    }
    StepLane(steps,branch,depth,editor)
}

@Composable private fun StepCard(
    node:FlowNode,index:Int,size:Int,expanded:Boolean,toggle:()->Unit,branch:Branch,
    editor:StepEditor,motion:StepMotion,move:(Int,Int)->Unit
){
    var menu by remember(editor.running){mutableStateOf<Boolean?>(null)}
    val receipt=editor.status[node.id]
    val colors=MiuixTheme.colorScheme
    val ink=when(receipt?.first){
        "failed" -> MaterialTheme.colorScheme.error
        "stopped","interrupted","skipped" -> colors.onSurfaceVariantSummary
        else -> colors.primary
    }
    val nested=node.kind!=FlowKind.Prompt
    val active=receipt?.first=="running"
    val paper by animateColorAsState(ink.copy(alpha=if(active).09f else 0f).compositeOver(colors.surfaceContainer),label="步骤状态")
    val edit={editor.request(StepAction.Edit(node))}
    val title=if(nested && node.title.isNotBlank())node.kind.label+" · "+node.title else node.caption
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.defaultColors(color=paper)){
        Column(Modifier.fillMaxWidth().clickable(enabled=receipt!=null || !editor.running || nested,role=Role.Button,
            onClickLabel=when {receipt!=null->uiString(R.string.work_view_chat); nested->uiString(R.string.work_switch_branch);else->uiString(R.string.work_edit_card)}){
            when {receipt!=null->editor.chat(); nested->toggle();else->edit()}
        }.animateContentSize(panelSpring())){
            Row(Modifier.fillMaxWidth().padding(start=12.dp,end=2.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.size(30.dp).background(ink.copy(alpha=.105f),CircleShape),contentAlignment=Alignment.Center){
                    when(receipt?.first){
                        "failed" -> Glyph("warning",16,tint=ink)
                        "stopped","interrupted" -> Glyph("stop",16,tint=ink)
                        "skipped" -> Glyph("right",15,tint=ink)
                        "success" -> Glyph("check",17,tint=ink)
                        "running" -> Glyph("play",15,tint=ink)
                        else -> Text((index+1).toString().padStart(2,'0'),style=workspaceMeta(),fontWeight=FontWeight.Bold,color=ink)
                    }
                }
                Column(Modifier.weight(1f).padding(start=11.dp,top=14.dp,bottom=14.dp)){
                    Text(title,style=workspaceTitle().copy(fontSize=15.sp),color=colors.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Spacer(Modifier.height(3.dp))
                    Text(node.preview,style=chatBody(),color=colors.onSurfaceVariantSummary,maxLines=3,overflow=TextOverflow.Ellipsis)
                }
                if(nested){
                    val angle by animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="分支展开")
                    Box(Modifier.size(36.dp,48.dp).clickable(onClick=toggle).graphicsLayer {rotationZ=angle},contentAlignment=Alignment.Center){
                        Glyph("down",16,if(expanded)uiString(R.string.work_collapse_branch) else uiString(R.string.work_expand_branch),colors.onSurfaceVariantSummary)
                    }
                }
                if(!editor.running){
                    if(size>1)StepGrip(motion,index,move)
                    Box {
                        WorkbenchIcon("more",uiString(R.string.work_card_actions, node.caption),true){menu=true}
                        if(menu!=null)WorkbenchMenu(menu==true,{menu=false},buildList {
                            add(WorkbenchChoice(uiString(R.string.work_edit_card),activate=edit))
                            if(index>0)add(WorkbenchChoice(uiString(R.string.work_move_up)){move(index,index-1)})
                            if(index<size-1)add(WorkbenchChoice(uiString(R.string.work_move_down)){move(index,index+1)})
                            val action=StepAction.Move(node,branch)
                            if(destinations(editor.root,action).isNotEmpty())add(WorkbenchChoice(uiString(R.string.work_move_to)){editor.request(action)})
                            add(WorkbenchChoice(uiString(R.string.work_delete_card)){editor.request(StepAction.Remove(node))})
                        },alignEnd=true)
                    }
                }
            }
            if(receipt!=null){
                val state=when(receipt.first){
                    "failed" -> uiString(R.string.work_failed_state)
                    "success" -> uiString(R.string.work_completed)
                    "stopped","interrupted" -> uiString(R.string.work_stopped_state)
                    "skipped" -> uiString(R.string.work_skipped)
                    else -> uiString(R.string.work_running_state)
                }
                Row(Modifier.fillMaxWidth().padding(start=16.dp,end=14.dp,bottom=13.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(state,color=ink,style=workspaceMeta(),fontWeight=FontWeight.SemiBold)
                    Text(remember(receipt,node.kind){workflowReceipt(receipt.first,node.kind,receipt.second)},Modifier.weight(1f),style=workspaceMeta(),maxLines=1,
                        overflow=TextOverflow.Ellipsis,color=colors.onSurfaceVariantSummary)
                    Glyph("chat",15,uiString(R.string.work_view_linked_chat),ink)
                }
            }
        }
    }
}

@Composable private fun StepDialog(action:StepAction.Edit,close:()->Unit,save:(FlowNode)->Unit){
    val node=action.node
    val create=action.appendTo!=null
    var name by remember(node){mutableStateOf(node.title)}
    var prompt by remember(node){mutableStateOf(node.prompt)}
    var match by remember(node){mutableStateOf(node.match)}
    var rule by remember(node){mutableStateOf(node.rule)}
    var repeat by remember(node){mutableIntStateOf(node.repeat)}
    var kind by remember(node){mutableStateOf(node.kind)}
    val model=kind==FlowKind.Condition && rule=="model"
    val valid=when(kind){
        FlowKind.Prompt -> prompt.isNotBlank()
        FlowKind.Condition -> if(model)prompt.isNotBlank() else match.isNotBlank()
        FlowKind.Loop -> true
    }
    WorkspaceDialog(close,if(create)uiString(R.string.work_create_step, node.kind.label) else uiString(R.string.work_edit_step, node.kind.label),text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            AideInput(name,{if(it.length<=96)name=it},label=uiString(R.string.work_card_name_optional))
            if(node.kind!=FlowKind.Prompt && node.no.isEmpty()){
                OptionRail(listOf(RailOption(uiString(R.string.work_branch)),RailOption(uiString(R.string.work_repeat))),
                    if(kind==FlowKind.Loop)uiString(R.string.work_repeat) else uiString(R.string.work_branch)){
                    kind=if(it==uiString(R.string.work_branch))FlowKind.Condition else FlowKind.Loop
                }
            }
            if(kind==FlowKind.Condition){
                val rules=listOf(uiString(R.string.work_model),uiString(R.string.work_contains),uiString(R.string.work_excludes))
                val ids=listOf("model","contains","notContains")
                OptionRail(rules.map {RailOption(it)},rules[ids.indexOf(rule).coerceAtLeast(0)]){rule=ids[rules.indexOf(it)]}
            }
            if(kind==FlowKind.Loop){
                SettingSlider(uiString(R.string.work_repeat),repeat,1..50,{uiString(R.string.work_repeat_count, it)}){repeat=it}
                Text(uiString(R.string.work_run_child_cards_in_order_use),style=workspaceBody())
            }else if(kind==FlowKind.Prompt || model){
                val label=if(model)uiString(R.string.work_condition_prompt) else uiString(R.string.work_prompt)
                AideInput(prompt,{if(it.length<=8192)prompt=it},Modifier.semantics {contentDescription=label},label=label,maxLines=7)
                if(model)Text(uiString(R.string.work_the_model_checks_this_condition_to),style=workspaceBody())
                StepVariables(prompt.length){prompt+=it}
            }else{
                AideInput(match,{if(it.length<=512)match=it},label=uiString(R.string.work_match_text),maxLines=3)
                Text(uiString(R.string.work_checks_the_previous_reply_case_sensitive),style=workspaceBody())
            }
        }
    },confirmButton={WorkbenchButton({
        val draft=node.copy(kind=kind,title=name.trim())
        save(when(kind){
            FlowKind.Prompt -> draft.copy(prompt=prompt)
            FlowKind.Loop -> draft.copy(repeat=repeat,rule="model",prompt="",match="")
            FlowKind.Condition -> draft.copy(rule=rule,prompt=if(model)prompt else "",match=if(model)"" else match)
        })
    },enabled=valid){Text(if(create)uiString(R.string.work_add) else uiString(R.string.work_save))}},dismissButton={WorkbenchButton(close){Text(uiString(R.string.work_cancel))}})
}

@Composable private fun StepVariables(length:Int,append:(String)->Unit){
    val touch=LocalTouch.current
    val colors=MiuixTheme.colorScheme
    val variables=remember {listOf(uiString(R.string.work_last_reply) to "{{last}}",uiString(R.string.work_iteration) to "{{index}}",uiString(R.string.work_message_number) to "{{round}}",uiString(R.string.work_tracked_files) to "{{file}}")}
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        variables.forEach {(label,token)->
            val enabled=length+token.length<=8192
            Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(colors.primary.copy(alpha=.068f))
                .clickable(enabled=enabled,role=Role.Button,onClickLabel=uiString(R.string.work_insert, label)){
                    append(token)
                    touch?.play(TouchCue.Detent)
                }.heightIn(min=48.dp).padding(vertical=6.dp),verticalArrangement=Arrangement.Center,
                horizontalAlignment=Alignment.CenterHorizontally){
                Text(label,style=workspaceMeta(),color=if(enabled)colors.primary else colors.onSurfaceVariantSummary)
                Text(token,style=workspaceMeta().copy(fontSize=11.sp),color=colors.onSurfaceVariantSummary)
            }
        }
    }
}
