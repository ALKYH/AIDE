package com.alky.aide

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.Card
import androidx.compose.material3.Text
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class FlowSheet { Library, Create, Rename, Delete, Schedule, Dsl, Generate, Import }

@Composable internal fun FlowPage(
    shelf:FlowShelf,session:ModelSession,model:String,ready:Boolean,phase:String,
    start:(SavedFlow)->Unit,openChat:(String)->Unit,openModel:()->Unit
) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val selected by pref(shelf.store,"selected","")
    val raw by pref(shelf.store,"item.$selected","")
    val receipt by pref(shelf.store,"report.$selected","")
    val flow=remember(selected,raw,receipt){if(selected.isBlank())null else shelf.get(selected)}
    LaunchedEffect(shelf){shelf.initialize()}
    val live=FlowRuns.live
    val run=live?.takeIf {it.project==shelf.project && it.id==selected}
    var error by remember(selected){mutableStateOf("")}
    var sheet by remember{mutableStateOf<FlowSheet?>(null)}
    var pending by remember{mutableStateOf(false)}
    var menu by remember{mutableStateOf(false)}
    fun change(action:()->Unit) {
        try {error="";action()}
        catch(e:Exception){error=e.localizedMessage ?: "未能保存工作流"}
    }
    fun manage(flow:SavedFlow,next:FlowSchedule,delete:Boolean=false) {
        if(pending || run!=null)return
        pending=true
        scope.launch {
            try{
                if(next.kind!="off")FlowDsl.validate(flow.spec)
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO){FlowAlarms.sync(ctx.applicationContext,shelf.project,flow.id,next)}
                    if(delete)shelf.delete(flow.id) else shelf.save(flow.copy(schedule=next))
                }
                error=if(!delete && flow.schedule.kind!="off" && next.kind=="off" && sheet!=FlowSheet.Schedule)
                    "编排已改变，请确认后重新开启定时运行" else ""
                sheet=null
            }catch(e:CancellationException){throw e}
            catch(e:Exception){sheet=null;error=e.localizedMessage ?: "未能更新定时计划"}
            finally{pending=false}
        }
    }
    val viewChat:()->Unit={if(flow!=null)change{openChat(flow.id)}}
    fun update(spec:FlowSpec) {
        if(flow==null || pending || run!=null)return
        change {
            if(flow.schedule.kind!="off") {
                FlowDsl.encode(spec)
                manage(flow.copy(spec=spec,report=null),FlowSchedule())
            }else shelf.save(flow.copy(spec=spec,report=null))
        }
    }
    val scroll=key(selected){rememberScrollState()}
    Box(Modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize().verticalScroll(scroll)
        .padding(start=WorkbenchGutter,end=WorkbenchGutter,top=6.dp,bottom=LocalDockInset.current+22.dp)) {
        WorkbenchToolbar(leading={
            Row(Modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled=!pending){sheet=FlowSheet.Library}
                .semantics {contentDescription="管理工作流"}.padding(start=5.dp,end=8.dp,top=7.dp,bottom=7.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text(flow?.spec?.name ?: "我的工作流",Modifier.weight(1f,fill=false),
                    style=workspaceTitle().copy(fontSize=22.sp,lineHeight=29.sp,fontWeight=FontWeight.Bold),
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                Spacer(Modifier.width(6.dp));Glyph("down",17)
            }
        }){
            ActionIcon("plus","新建工作流",!pending){sheet=FlowSheet.Create}
            Box{
                ActionIcon("more","工作流管理",!pending){menu=true}
                WorkbenchMenu(menu,{menu=false},buildList {
                    add(WorkbenchChoice("我的工作流"){sheet=FlowSheet.Library})
                    add(WorkbenchChoice("导入 DSL"){sheet=FlowSheet.Import})
                    if(flow!=null){
                        add(WorkbenchChoice("查看与编辑 DSL",run==null){sheet=FlowSheet.Dsl})
                        add(WorkbenchChoice("重命名",run==null){sheet=FlowSheet.Rename})
                        add(WorkbenchChoice("创建副本"){change{shelf.create(flow.spec.copy(name=flow.spec.name.take(59)+" · 副本"))}})
                        add(WorkbenchChoice("删除工作流",run==null){sheet=FlowSheet.Delete})
                    }
                },alignEnd=true)
            }
        }
        if(live!=null && live.project==shelf.project && run==null){
            WorkbenchButton({shelf.select(live.id)},Modifier.fillMaxWidth(),emphasis=WorkbenchEmphasis.Secondary){
                Glyph("play",16);Spacer(Modifier.width(7.dp));Text("正在执行 · "+shelf.title(live.id),maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        if(flow==null){
            Card(Modifier.fillMaxWidth()){
                Column(Modifier.fillMaxWidth().padding(22.dp),horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Glyph("workflow",34,tint=MaterialTheme.colorScheme.primary)
                    Text("把一组提示词编排成对话",style=workspaceTitle())
                    WorkbenchButton({sheet=FlowSheet.Create},emphasis=WorkbenchEmphasis.Primary){Text("新建工作流")}
                    WorkbenchButton({sheet=FlowSheet.Generate}){Glyph("skill",17);Text("  AI 生成")}
                }
            }
        }else key(flow.id){
            val steps=flow.spec.steps
            val valid=remember(flow.spec){runCatching {FlowDsl.validate(flow.spec)}.exceptionOrNull()?.message}
            FlowOverview(flow,run,model,phase,ready && live==null && !pending,
                play={if(valid==null){error="";start(flow)}else error=valid},
                schedule={if(run==null && !pending)sheet=FlowSheet.Schedule},
                chat=viewChat,generate={sheet=FlowSheet.Generate})
            PanelExpansion(error.isNotBlank()){
                Text(error,Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=9.dp),style=workspaceBody(),color=MaterialTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth().padding(start=6.dp,end=6.dp,top=18.dp,bottom=10.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text("流程编排",style=workspaceTitle())
                Spacer(Modifier.weight(1f))
                Text(if(run!=null)"正在运行" else if(valid!=null)"草稿 · 已保存" else "已自动保存",
                    style=workspaceMeta(),color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if(flow.schedule.kind!="off" && run==null)
                Text("修改编排会暂停定时运行",Modifier.padding(start=6.dp,bottom=8.dp),style=workspaceMeta())
            val previous=remember(flow.report,steps){
                val cards=flow.report?.cards.orEmpty().toMutableMap()
                fun skipped(nodes:List<FlowNode>){
                    nodes.forEach {n->
                        if(n.id !in cards)cards[n.id]="skipped" to "本次未进入该分支"
                        skipped(n.yes);skipped(n.no)
                    }
                }
                if(flow.report?.state=="success")skipped(steps)
                cards
            }
            FlowEditor(steps,run?.cards ?: previous,run!=null || pending,
                {update(flow.spec.copy(steps=it))},viewChat,scroll)
        }
    }
    val threshold=with(androidx.compose.ui.platform.LocalDensity.current){174.dp.roundToPx()}
    val pinned by remember(scroll,threshold){derivedStateOf {scroll.value>threshold}}
    androidx.compose.animation.AnimatedVisibility(run!=null && pinned,
        enter=androidx.compose.animation.slideInVertically { -it }+androidx.compose.animation.fadeIn(),
        exit=androidx.compose.animation.slideOutVertically { -it }+androidx.compose.animation.fadeOut(),
        modifier=Modifier.align(Alignment.TopCenter).padding(horizontal=WorkbenchGutter,vertical=4.dp)){
        if(run!=null)Card(Modifier.fillMaxWidth()){
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary.copy(.10f)).padding(start=14.dp,end=3.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Glyph("workflow",19,tint=MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f).clickable(onClick=viewChat).padding(vertical=7.dp)){
                    Text("第 "+run.sent.coerceAtLeast(1)+" 条消息",style=workspaceBody())
                    Text(phase.ifBlank {run.detail},style=workspaceMeta(),maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                ActionIcon("chat","查看执行对话",onClick=viewChat)
                ActionIcon("stop","停止工作流",onClick=run::stop)
            }
        }
    }
    }
    DialogRequest(sheet){request->
        val close={sheet=null}
        when(request){
            FlowSheet.Library -> WorkspaceDialog(close,"我的工作流",text={
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())){
                    for(id in shelf.ids()){
                        val item=remember(id,raw){shelf.get(id)} ?: continue
                        top.yukonga.miuix.kmp.basic.BasicComponent(title=item.spec.name,
                            summary=if(live?.id==id)"正在运行" else item.schedule.label(),
                            startAction={Box(Modifier.padding(end=10.dp)){Glyph("workflow",18)}},
                            endActions={if(id==selected)Glyph("check",18,tint=MaterialTheme.colorScheme.primary)},
                            onClick={shelf.select(id);close()})
                    }
                }
            },confirmButton={WorkbenchButton({sheet=FlowSheet.Create}){Text("新建工作流")}},
                dismissButton={WorkbenchButton(close){Text("关闭")}})
            FlowSheet.Create,FlowSheet.Rename -> {
                val create=request==FlowSheet.Create
                var name by remember(request){mutableStateOf(if(create)"" else flow?.spec?.name.orEmpty())}
                WorkspaceDialog(close,if(create)"新建工作流" else "重命名",text={
                    AideInput(name,{if(it.length<=64)name=it.replace('\n',' ')},label="工作流名称")
                },confirmButton={WorkbenchButton({
                    change{
                        if(create)shelf.create(FlowSpec(name.trim(),emptyList()))
                        else if(flow!=null && run==null)shelf.save(flow.copy(spec=flow.spec.copy(name=name.trim())))
                        close()
                    }
                },enabled=name.isNotBlank()){Text(if(create)"创建" else "保存")}},
                    dismissButton={WorkbenchButton(close){Text("取消")}})
            }
            FlowSheet.Delete -> if(flow!=null)WorkspaceDialog(close,"删除工作流",text={
                Text("删除「"+flow.spec.name+"」和定时计划。已产生的对话会保留在对话历史中。")
            },confirmButton={WorkbenchButton({manage(flow,FlowSchedule(),delete=true)},enabled=!pending){Text("删除")}},
                dismissButton={WorkbenchButton(close){Text("取消")}})
            FlowSheet.Schedule -> if(flow!=null)FlowScheduleDialog(flow.schedule,close){manage(flow,it)}
            FlowSheet.Generate,FlowSheet.Dsl,FlowSheet.Import -> FlowSourceDialog(
                if(request==FlowSheet.Dsl)flow?.spec else null,request==FlowSheet.Generate,model,
                generate={FlowModel(ctx,session).generate(it)},dismiss=close,modelSettings={close();openModel()}){spec->
                    if(request==FlowSheet.Dsl)update(spec) else shelf.create(spec)
                    close()
                }
        }
    }
}

@Composable private fun FlowOverview(flow:SavedFlow,run:FlowLive?,model:String,phase:String,ready:Boolean,
    play:()->Unit,schedule:()->Unit,chat:()->Unit,generate:()->Unit) {
    val colors=MaterialTheme.colorScheme
    val stamp=flow.report
    val state=if(run!=null)"running" else stamp?.state
    val accent by animateColorAsState(when(state){
        "failed" -> colors.error
        "stopped","interrupted" -> colors.onSurfaceVariant
        else -> colors.primary
    },label="工作流状态")
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(accent.copy(.10f),accent.copy(.018f))))
            .padding(horizontal=13.dp,vertical=12.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.size(40.dp).background(accent.copy(.12f),CircleShape),contentAlignment=Alignment.Center){
                    Glyph("workflow",22,tint=accent)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(onClick=chat)){
                    Text(when(state){
                        "success" -> "执行完成"
                        "running" -> "正在执行"
                        "stopped" -> "已停止"
                        "interrupted" -> "运行中断"
                        "failed" -> "执行失败"
                        else -> "专属对话"
                    },style=workspaceTitle(),color=accent)
                    val detail=when{
                        run!=null -> "第 "+run.sent.coerceAtLeast(1)+" 条 · "+phase.ifBlank {run.detail}
                        stamp!=null -> (if(stamp.timed)"定时 · " else "")+DateTimeFormatter.ofPattern("MM/dd HH:mm")
                            .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(stamp.time))+" · "+stamp.sent+" 条消息"
                        else -> model
                    }
                    Text(detail,style=workspaceMeta(),maxLines=1,overflow=TextOverflow.Ellipsis,color=colors.onSurfaceVariant)
                }
                Spacer(Modifier.width(6.dp))
                WorkbenchButton({if(run!=null)run.stop() else play()},enabled=run!=null || ready,emphasis=WorkbenchEmphasis.Primary){
                    Glyph(if(run!=null)"stop" else "play",16);Spacer(Modifier.width(5.dp));Text(if(run!=null)"停止" else "运行")
                }
            }
            if(run==null && stamp!=null && stamp.state!="success"){
                Text(stamp.message,Modifier.padding(top=10.dp).clickable(onClick=chat),style=workspaceBody(),color=accent,maxLines=4,overflow=TextOverflow.Ellipsis)
            }
            PanelExpansion(run!=null){
                val n=flow.spec.steps.count {run?.cards?.get(it.id)?.first=="success"}
                val progress by animateFloatAsState(n.toFloat()/flow.spec.steps.size.coerceAtLeast(1),label="工作流进度")
                Box(Modifier.padding(top=12.dp).fillMaxWidth().height(3.dp).clip(CircleShape).background(accent.copy(.12f))){
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(accent))
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                FlowShortcut("flowClock",if(flow.schedule.kind=="off")"定时" else flow.schedule.label(),"定时运行",schedule,run==null)
                FlowShortcut("chat","对话","查看工作流对话",chat)
                FlowShortcut("skill","AI 生成","AI 生成工作流",generate,run==null)
            }
        }
    }
}

@Composable private fun RowScope.FlowShortcut(icon:String,label:String,description:String,click:()->Unit,enabled:Boolean=true){
    Row(Modifier.weight(if(icon=="flowClock" && label.length>4)1.5f else 1f).heightIn(min=42.dp)
        .clip(RoundedCornerShape(14.dp)).clickable(enabled=enabled,onClick=click)
        .semantics {contentDescription=description},verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
        val tint=MaterialTheme.colorScheme.onSurface.copy(if(enabled).84f else .38f)
        Glyph(icon,16,tint=tint);Spacer(Modifier.width(5.dp))
        Text(label,style=workspaceBody().copy(fontSize=13.sp),color=tint,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}

/** Keep a scheduled turn reachable even if another project is on screen.
 * Do not show model output or switch conversations until the user requests it. */
@Composable internal fun FlowStatusLink(run:FlowLive?,inside:Boolean,open:(FlowLive)->Unit){
    val current=run?.takeIf {it.timed && !inside}
    androidx.compose.animation.AnimatedVisibility(current!=null){
        val active=remember {current} ?: return@AnimatedVisibility
        val accent=MaterialTheme.colorScheme.primary
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp)
            .clip(RoundedCornerShape(18.dp)).background(accent.copy(alpha=.09f))
            .clickable {open(active)}.heightIn(min=44.dp).padding(start=14.dp,end=6.dp),
            verticalAlignment=Alignment.CenterVertically){
            Glyph("flowClock",18,tint=accent)
            Spacer(Modifier.width(10.dp))
            Text(if(active.pending!=null)"定时工作流 · 点按继续" else "定时工作流 · 第 "+active.sent.coerceAtLeast(1)+" 轮",
                modifier=Modifier.weight(1f),color=accent,style=workspaceBody())
            ActionIcon("stop","停止定时任务"){active.stop()}
        }
    }
}
