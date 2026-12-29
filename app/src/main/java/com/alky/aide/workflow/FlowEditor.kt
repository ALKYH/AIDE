package com.alky.aide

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
    FlowKind.Prompt -> "提示词"
    FlowKind.Condition -> "条件"
    FlowKind.Loop -> "循环"
}
private val FlowKind.icon get()=when(this){
    FlowKind.Prompt -> "chat"
    FlowKind.Condition -> "graph"
    FlowKind.Loop -> "refresh"
}
private val FlowNode.caption get()=title.ifBlank {kind.label}
private val FlowNode.preview get()=when(kind){
    FlowKind.Prompt -> prompt
    FlowKind.Loop -> "重复 ${repeat} 次 · ${yes.size} 张卡片"
    FlowKind.Condition -> when(rule){
        "contains" -> "上一条回复包含「$match」"
        "notContains" -> "上一条回复不包含「$match」"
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

private fun List<FlowNode>.cardCount():Int=sumOf {1+it.yes.cardCount()+it.no.cardCount()}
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
            add(Branch(node.id) to if(node.kind==FlowKind.Loop)"$title · 循环内" else "$title · 满足条件")
            visit(node.yes,depth+1,if(node.kind==FlowKind.Condition)"${number}A." else "$number.")
            if(node.kind==FlowKind.Condition){
                add(Branch(node.id,true) to "$title · 否则")
                visit(node.no,depth+1,"${number}B.")
            }
        }
    }
    add(Branch() to "主流程")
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
    onChange:(List<FlowNode>)->Unit,onOpenChat:()->Unit,scroll:ScrollState?=null
){
    var dialog by remember { mutableStateOf<StepAction?>(null) }
    LaunchedEffect(running){if(running)dialog=null}
    val count=remember(steps){steps.cardCount()}
    val editor=StepEditor(steps,status,running,scroll,count<200,onOpenChat,{dialog=it}){branch,items->
        if(!running)onChange(steps.updateBranch(branch){items})
    }
    Column(Modifier.fillMaxWidth()){
        StepLane(steps,Branch(),1,editor)
        PanelExpansion(!running){
            if(count>=200)Text("已达到 200 张卡片上限",style=workspaceMeta(),color=MiuixTheme.colorScheme.onSurfaceVariantSummary)
            else Card(Modifier.fillMaxWidth()){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    FlowKind.entries.forEach {kind->
                        val label=when(kind){
                            FlowKind.Prompt -> "新建卡片"
                            FlowKind.Condition -> "新建条件"
                            FlowKind.Loop -> "循环"
                        }
                        WorkbenchButton({editor.add(Branch(),kind)},Modifier.weight(1f)){
                            Glyph(if(kind==FlowKind.Prompt)"plus" else kind.icon,17)
                            Spacer(Modifier.width(5.dp))
                            Text(label,style=workspaceBody())
                        }
                    }
                }
            }
        }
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
            is StepAction.Remove -> WorkspaceDialog(close,"删除卡片",text={
                val children=action.node.yes.cardCount()+action.node.no.cardCount()
                Text("删除「${action.node.caption}」"+if(children==0)"？" else "及其中的 $children 张子卡片？")
            },confirmButton={WorkbenchButton({finish(steps.updateStep(action.node.id){null})}){Text("删除")}},
                dismissButton={WorkbenchButton(close){Text("取消")}})
            is StepAction.Move -> WorkspaceDialog(close,"移动到",text={
                val options=remember(steps,action){destinations(steps,action)}
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())){
                    if(options.isEmpty())Text("暂无其他分支。可拖动卡片右侧的手柄调整顺序。",style=workspaceBody())
                    options.forEach {(branch,label)->
                        SettingsAction(label){
                            finish(steps.updateStep(action.node.id){null}.updateBranch(branch){it+action.node})
                        }
                    }
                }
            },confirmButton={WorkbenchButton(close){Text("取消")}})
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
                        StepBranch(node.yes,Branch(node.id),if(node.kind==FlowKind.Loop)"每轮执行" else "满足条件",depth+1,editor)
                        if(node.kind==FlowKind.Condition)StepBranch(node.no,Branch(node.id,true),"否则",depth+1,editor)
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
        Text(if(steps.isEmpty())"未添加" else "${steps.size}",style=workspaceMeta(),color=colors.onSurfaceVariantSummary)
        Spacer(Modifier.weight(1f))
        if(!editor.running && editor.canAdd)Box {
            WorkbenchIcon("plus","添加到$label",true){menu=true}
            if(menu!=null)WorkbenchMenu(menu==true,{menu=false},FlowKind.entries.filter {it==FlowKind.Prompt || depth<6}.map {kind->
                WorkbenchChoice("添加"+kind.label){editor.add(branch,kind)}
            },alignEnd=true)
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
            onClickLabel=when {receipt!=null->"查看对话"; nested->"切换分支";else->"编辑卡片"}){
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
                        Glyph("down",16,if(expanded)"收起分支" else "展开分支",colors.onSurfaceVariantSummary)
                    }
                }
                if(!editor.running){
                    if(size>1)StepGrip(motion,index,move)
                    Box {
                        WorkbenchIcon("more","卡片操作 · ${node.caption}",true){menu=true}
                        if(menu!=null)WorkbenchMenu(menu==true,{menu=false},buildList {
                            add(WorkbenchChoice("编辑卡片",activate=edit))
                            if(index>0)add(WorkbenchChoice("向上移动"){move(index,index-1)})
                            if(index<size-1)add(WorkbenchChoice("向下移动"){move(index,index+1)})
                            val action=StepAction.Move(node,branch)
                            if(destinations(editor.root,action).isNotEmpty())add(WorkbenchChoice("移动到…"){editor.request(action)})
                            add(WorkbenchChoice("删除卡片"){editor.request(StepAction.Remove(node))})
                        },alignEnd=true)
                    }
                }
            }
            if(receipt!=null){
                val state=when(receipt.first){
                    "failed" -> "失败"
                    "success" -> "已完成"
                    "stopped","interrupted" -> "已停止"
                    "skipped" -> "已跳过"
                    else -> "执行中"
                }
                Row(Modifier.fillMaxWidth().padding(start=16.dp,end=14.dp,bottom=13.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(state,color=ink,style=workspaceMeta(),fontWeight=FontWeight.SemiBold)
                    Text(receipt.second,Modifier.weight(1f),style=workspaceMeta(),maxLines=1,
                        overflow=TextOverflow.Ellipsis,color=colors.onSurfaceVariantSummary)
                    Glyph("chat",15,"查看对应对话",ink)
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
    val model=node.kind==FlowKind.Condition && rule=="model"
    val valid=when(node.kind){
        FlowKind.Prompt -> prompt.isNotBlank()
        FlowKind.Condition -> if(model)prompt.isNotBlank() else match.isNotBlank()
        FlowKind.Loop -> true
    }
    WorkspaceDialog(close,(if(create)"新建" else "编辑")+node.kind.label,text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            AideInput(name,{if(it.length<=96)name=it},label="卡片名称（可选）")
            if(node.kind==FlowKind.Condition){
                val rules=listOf("模型判断","包含","不包含")
                val ids=listOf("model","contains","notContains")
                OptionRail(rules.map {RailOption(it)},rules[ids.indexOf(rule).coerceAtLeast(0)]){rule=ids[rules.indexOf(it)]}
            }
            if(node.kind==FlowKind.Loop){
                SettingSlider("循环次数",repeat,1..50,{"$it 次"}){repeat=it}
                Text("每轮按顺序执行子卡片。可在提示词中用 {{index}} 表示从 1 开始的轮次。",style=workspaceBody())
            }else if(node.kind==FlowKind.Prompt || model){
                val label=if(model)"条件路由提示词" else "提示词"
                AideInput(prompt,{if(it.length<=8192)prompt=it},Modifier.semantics {contentDescription=label},label=label,maxLines=7)
                if(model)Text("描述要判断的条件，模型的回答将决定执行哪个分支。",style=workspaceBody())
                StepVariables(prompt.length){prompt+=it}
            }else{
                AideInput(match,{if(it.length<=512)match=it},label="匹配内容",maxLines=3)
                Text("检查上一条提示词的回复，区分大小写。",style=workspaceBody())
            }
        }
    },confirmButton={WorkbenchButton({
        val draft=node.copy(title=name.trim())
        save(when(node.kind){
            FlowKind.Prompt -> draft.copy(prompt=prompt)
            FlowKind.Loop -> draft.copy(repeat=repeat)
            FlowKind.Condition -> draft.copy(rule=rule,prompt=if(model)prompt else "",match=if(model)"" else match)
        })
    },enabled=valid){Text(if(create)"添加" else "保存")}},dismissButton={WorkbenchButton(close){Text("取消")}})
}

@Composable private fun StepVariables(length:Int,append:(String)->Unit){
    val touch=LocalTouch.current
    val colors=MiuixTheme.colorScheme
    val variables=remember {listOf("上一条回复" to "{{last}}","循环轮次" to "{{index}}","发送序号" to "{{round}}")}
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        variables.forEach {(label,token)->
            val enabled=length+token.length<=8192
            Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(colors.primary.copy(alpha=.068f))
                .clickable(enabled=enabled,role=Role.Button,onClickLabel="插入$label"){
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
