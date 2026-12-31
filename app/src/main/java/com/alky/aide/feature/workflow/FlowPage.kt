package com.alky.aide

import com.alky.aide.engine.FlowKind
import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec
import com.alky.aide.engine.cardCount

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
import androidx.compose.ui.graphics.graphicsLayer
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

private enum class FlowSheet { Library, Create, Rename, Delete, Bind, Unbind, Schedule, Launchers, Dsl, Generate, Import, Resume, Restart }

@Composable internal fun FlowPage(
    shelf:FlowShelf,session:ModelSession,model:String,thread:String,ready:Boolean,phase:String,tasks:()->Unit,
    start:(SavedFlow,String?)->Unit,resume:(SavedFlow,ConfirmedStep?)->Unit,openChat:(String)->Unit,openModel:()->Unit
) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val selected by pref(shelf.store,"selected","")
    val raw by pref(shelf.store,"item.$selected","")
    val receipt by pref(shelf.store,"report.$selected","")
    val bookmark by pref(shelf.store,"checkpoint.$selected","")
    val saved=remember(bookmark){FlowBookmark.parse(bookmark)}
    val flow=remember(selected,raw,receipt){if(selected.isBlank())null else shelf.get(selected)}
    LaunchedEffect(shelf){shelf.initialize()}
    val live=FlowRuns.live
    val run=live?.takeIf {it.project==shelf.project && it.id==selected}
    var error by remember(selected){mutableStateOf("")}
    var sheet by remember{mutableStateOf<FlowSheet?>(null)}
    var pending by remember{mutableStateOf(false)}
    var menu by remember{mutableStateOf(false)}
    var insert by remember(selected){mutableStateOf<FlowKind?>(null)}
    val canAdd=remember(flow?.spec){(flow?.spec?.steps?.cardCount() ?: 0)<200}
    fun change(action:()->Unit) {
        try {error="";action()}
        catch(e:Exception){error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_save_workflow)}
    }
    fun manage(flow:SavedFlow,next:FlowSchedule,delete:Boolean=false) {
        if(pending || run!=null)return
        pending=true
        scope.launch {
            try{
                if(next.kind!="off")FlowDsl.validate(flow.spec)
                if(next.kind=="share")require(flow.spec.steps.firstOrNull()?.kind==FlowKind.Prompt){uiString(R.string.work_start_with_a_prompt_card_to)}
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO){FlowAlarms.sync(ctx.applicationContext,shelf.project,flow.id,next)}
                    if(delete)shelf.delete(flow.id) else shelf.save(flow.copy(schedule=next))
                }
                error=if(!delete && flow.schedule.kind!="off" && next.kind=="off" && sheet!=FlowSheet.Schedule)
                    uiString(R.string.work_workflow_changed_review_it_and_re) else ""
                sheet=null
            }catch(e:CancellationException){throw e}
            catch(e:Exception){sheet=null;error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_update_trigger)}
            finally{pending=false}
        }
    }
    val viewChat:()->Unit={if(flow!=null)change{openChat(flow.thread)}}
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
    // Reveal a newly appended top-level step even in long, nested workflows.
    var appended by remember(selected){mutableStateOf<String?>(null)}
    LaunchedEffect(flow?.spec?.steps?.lastOrNull()?.id){
        if(appended!=null && appended==flow?.spec?.steps?.lastOrNull()?.id){
            appended=null
            withFrameNanos { }
            scroll.animateScrollTo(scroll.maxValue)
        }
    }
    Box(Modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize().verticalScroll(scroll)
        .padding(start=WorkbenchGutter,end=WorkbenchGutter,top=6.dp,bottom=LocalDockInset.current+90.dp)) {
        WorkbenchToolbar(leading={
            Row(Modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled=!pending){sheet=FlowSheet.Library}
                .semantics {contentDescription=uiString(R.string.work_manage_workflows)}.padding(start=5.dp,end=8.dp,top=7.dp,bottom=7.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text(flow?.spec?.name ?: uiString(R.string.work_my_workflows),Modifier.weight(1f,fill=false),
                    style=workspaceTitle().copy(fontSize=22.sp,lineHeight=29.sp,fontWeight=FontWeight.Bold),
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                Spacer(Modifier.width(6.dp));Glyph("down",17)
            }
        }){
            Box{
                ActionIcon("more",uiString(R.string.work_workflow_options),!pending){menu=true}
                WorkbenchMenu(menu,{menu=false},buildList {
                    add(WorkbenchChoice(uiString(R.string.work_new_workflow)){sheet=FlowSheet.Create})
                    add(WorkbenchChoice(uiString(R.string.work_import_dsl)){sheet=FlowSheet.Import})
                    add(WorkbenchChoice(uiString(R.string.work_history_and_undo)){tasks()})
                    if(flow!=null){
                        if(flow.thread!=thread)add(WorkbenchChoice(uiString(R.string.work_link_current_chat),ready && run==null){sheet=FlowSheet.Bind})
                        if(flow.thread!=flow.id)add(WorkbenchChoice(uiString(R.string.work_use_a_separate_chat),ready && run==null){sheet=FlowSheet.Unbind})
                        add(WorkbenchChoice(uiString(R.string.work_view_or_edit_dsl),run==null){sheet=FlowSheet.Dsl})
                        add(WorkbenchChoice(uiString(R.string.work_home_screen_and_tile)){sheet=FlowSheet.Launchers})
                        add(WorkbenchChoice(uiString(R.string.work_rename),run==null){sheet=FlowSheet.Rename})
                        add(WorkbenchChoice(uiString(R.string.work_duplicate)){change{shelf.create(flow.spec.copy(name=flow.spec.name.take(59)+" · 副本"))}})
                        add(WorkbenchChoice(uiString(R.string.work_delete_workflow),run==null){sheet=FlowSheet.Delete})
                    }
                },alignEnd=true)
            }
        }
        if(live!=null && live.project==shelf.project && run==null){
            WorkbenchButton({shelf.select(live.id)},Modifier.fillMaxWidth(),emphasis=WorkbenchEmphasis.Secondary){
                Glyph("play",16);Spacer(Modifier.width(7.dp));Text(uiString(R.string.work_running_prefix)+shelf.title(live.id),maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        if(flow==null){
            Card(Modifier.fillMaxWidth()){
                Column(Modifier.fillMaxWidth().padding(22.dp),horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Glyph("workflow",34,tint=MaterialTheme.colorScheme.primary)
                    Text(uiString(R.string.work_turn_prompts_into_a_conversation),style=workspaceTitle())
                    WorkbenchButton({sheet=FlowSheet.Create},emphasis=WorkbenchEmphasis.Primary){Text(uiString(R.string.work_new_workflow))}
                    WorkbenchButton({sheet=FlowSheet.Generate}){Glyph("skill",17);Text(uiString(R.string.work_generate_with_ai))}
                }
            }
            FlowEditor(emptyList(),emptyMap(),pending,{steps->
                change{shelf.create(FlowSpec(steps.first().title.take(64).ifBlank {"新工作流"},steps))}
            },viewChat,scroll,insert,{insert=null})
        }else key(flow.id){
            val steps=flow.spec.steps
            val valid=remember(flow.spec){runCatching {FlowDsl.validate(flow.spec)}.exceptionOrNull()?.message}
            FlowOverview(flow,run,model,phase,flow.thread==thread,ready && live==null && !pending,
                play={if(valid==null){error="";if(bookmark.isNotBlank())sheet=FlowSheet.Restart else start(flow,null)}else error=workError(valid)},
                schedule={if(run==null && !pending)sheet=FlowSheet.Schedule},
                chat=viewChat,generate={sheet=FlowSheet.Generate})
            PanelExpansion(saved!=null && run==null){
                if(saved!=null)WorkbenchButton({sheet=FlowSheet.Resume},Modifier.fillMaxWidth().padding(top=8.dp),
                    enabled=ready && live==null && !pending,emphasis=WorkbenchEmphasis.Secondary){
                    Glyph("history",17)
                    Text(uiString(R.string.resume_steps,saved.path.length))
                }
            }
            PanelExpansion(error.isNotBlank()){
                Text(error,Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=9.dp),style=workspaceBody(),color=MaterialTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth().padding(start=6.dp,end=6.dp,top=18.dp,bottom=10.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text(uiString(R.string.work_steps),style=workspaceTitle())
                Spacer(Modifier.weight(1f))
                Text(if(run!=null)uiString(R.string.work_workflow_running) else if(valid!=null)uiString(R.string.work_draft_saved) else uiString(R.string.work_autosaved),
                    style=workspaceMeta(),color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if(flow.schedule.kind!="off" && run==null){
                val notes by produceState("",flow.id,flow.schedule){
                    if(flow.schedule.scheduled){
                        val app=ctx.applicationContext
                        suspend fun refresh(){value=withContext(Dispatchers.IO){FlowAlarms.notes(app,shelf.project,flow.id)}}
                        val scope=this
                        val stop=FlowAlarms.observe(app,shelf.project){scope.launch {refresh()}}
                        try{refresh();awaitCancellation()}finally{stop()}
                    }
                }
                Text(listOf(notes,uiString(R.string.work_editing_pauses_automatic_triggers)).filter {it.isNotBlank()}.joinToString(" · "),
                    Modifier.padding(start=6.dp,bottom=8.dp),style=workspaceMeta())
            }
            val previous=remember(flow.report,steps){
                val cards=flow.report?.cards.orEmpty().toMutableMap()
                fun skipped(nodes:List<FlowNode>){
                    nodes.forEach {n->
                        if(n.id !in cards)cards[n.id]="skipped" to uiString(R.string.work_branch_not_taken)
                        skipped(n.yes);skipped(n.no)
                    }
                }
                if(flow.report?.state=="success")skipped(steps)
                cards
            }
            FlowEditor(steps,run?.cards ?: previous,run!=null || pending,
                {next->
                    if(next.size==steps.size+1 && next.dropLast(1)==steps)appended=next.last().id
                    update(flow.spec.copy(steps=next))
                },viewChat,scroll,insert,{insert=null})
        }
    }
    androidx.compose.animation.AnimatedVisibility(run==null && canAdd && !pending,
        modifier=Modifier.align(Alignment.BottomEnd).padding(end=WorkbenchGutter,bottom=LocalDockInset.current+14.dp),
        enter=androidx.compose.animation.fadeIn()+androidx.compose.animation.scaleIn(initialScale=.82f),
        exit=androidx.compose.animation.fadeOut()+androidx.compose.animation.scaleOut(targetScale=.82f)){
        key(selected){
            var opened by remember{mutableStateOf(false)}
            val angle by animateFloatAsState(if(opened)45f else 0f,panelSpring(),label="新建菜单")
            val touch=LocalTouch.current
            val colors=MaterialTheme.colorScheme
            Box{
                top.yukonga.miuix.kmp.basic.FloatingActionButton({
                    touch?.play(TouchCue.Open)
                    opened=true
                },minWidth=54.dp,minHeight=54.dp,containerColor=colors.primary){
                    Box(Modifier.graphicsLayer {rotationZ=angle}){
                        Glyph("plus",24,uiString(R.string.work_add_step),tint=colors.onPrimary)
                    }
                }
                WorkbenchMenu(opened,{opened=false},stepChoices{insert=it},alignEnd=true)
            }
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
                    Text(uiString(R.string.work_message, run.sent.coerceAtLeast(1)),style=workspaceBody())
                    Text(phase.ifBlank {run.detail},style=workspaceMeta(),maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                ActionIcon("chat",uiString(R.string.work_view_run_in_chat),onClick=viewChat)
                ActionIcon("stop",uiString(R.string.work_stop_workflow),onClick=run::stop)
            }
        }
    }
    }
    DialogRequest(sheet){request->
        val close={sheet=null}
        when(request){
            FlowSheet.Resume,FlowSheet.Restart -> if(flow!=null){
                val continuing=request==FlowSheet.Resume
                val unresolved=continuing && saved?.pending?.isNotBlank()==true
                val missingInput=unresolved && saved?.needsShare==true
                var manual by remember(flow.id,request,bookmark){mutableStateOf(missingInput)}
                var response by remember(flow.id,request,bookmark){mutableStateOf("")}
                val title=uiString(if(continuing)R.string.resume_action else R.string.resume_restart)
                val node=if(unresolved)remember(flow.spec,saved){
                    fun find(steps:List<FlowNode>):FlowNode?=steps.firstNotNullOfOrNull {
                        if(it.id==saved?.pending)it else find(it.yes) ?: find(it.no)
                    }
                    find(flow.spec.steps)
                }else null
                val condition=node?.kind==FlowKind.Condition
                WorkspaceDialog(close,title,text={
                    Column {
                        Text(uiString(when{
                            !continuing -> R.string.resume_discard
                            missingInput -> R.string.resume_shared_input
                            unresolved -> R.string.resume_pending
                            else -> R.string.resume_confirm
                        }),style=workspaceBody())
                        if(node!=null){
                            Text(node.title.ifBlank {node.prompt}.take(128),Modifier.padding(vertical=8.dp),
                                style=workspaceBody(),color=MaterialTheme.colorScheme.onSurfaceVariant)
                            if(!missingInput)WorkbenchButton({manual=!manual},Modifier.fillMaxWidth()){
                                Text(uiString(if(manual)R.string.resume_retry_instead else R.string.resume_record))
                            }
                            PanelExpansion(manual){
                                AideInput(response,{if(it.length<=8192)response=it},
                                    label=uiString(if(condition)R.string.resume_condition else R.string.resume_result))
                            }
                        }
                    }
                },confirmButton={WorkbenchButton({
                    val handoff=if(manual)ConfirmedStep(checkNotNull(saved),response.trim()) else null
                    close()
                    if(continuing)resume(flow,handoff) else start(flow,bookmark)
                },enabled=ready && live==null && !pending && (!manual || (response.isNotBlank() &&
                    (!condition || response.trim().uppercase() in setOf("YES","NO","是","否"))))){
                    Text(when{
                        manual -> uiString(R.string.resume_accept)
                        unresolved -> uiString(R.string.resume_retry_step)
                        else -> title
                    })
                }}, dismissButton={WorkbenchButton(close){Text(uiString(R.string.work_cancel))}})
            }
            FlowSheet.Library -> WorkspaceDialog(close,uiString(R.string.work_my_workflows),text={
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())){
                    for(id in shelf.ids()){
                        val item=remember(id,raw){shelf.get(id)} ?: continue
                        top.yukonga.miuix.kmp.basic.BasicComponent(title=item.spec.name,
                            summary=(if(item.thread==thread)uiString(R.string.work_current_chat_prefix) else if(item.thread!=id)uiString(R.string.work_linked_chat) else "")+
                                if(live?.id==id)uiString(R.string.work_workflow_running) else item.schedule.displayLabel(),
                            startAction={Box(Modifier.padding(end=10.dp)){Glyph("workflow",18)}},
                            endActions={if(id==selected)Glyph("check",18,tint=MaterialTheme.colorScheme.primary)},
                            onClick={shelf.select(id);close()})
                    }
                }
            },confirmButton={WorkbenchButton({sheet=FlowSheet.Create}){Text(uiString(R.string.work_new_workflow))}},
                dismissButton={WorkbenchButton(close){Text(uiString(R.string.work_close))}})
            FlowSheet.Create,FlowSheet.Rename -> {
                val create=request==FlowSheet.Create
                var name by remember(request){mutableStateOf(if(create)"" else flow?.spec?.name.orEmpty())}
                WorkspaceDialog(close,if(create)uiString(R.string.work_new_workflow) else uiString(R.string.work_rename),text={
                    AideInput(name,{if(it.length<=64)name=it.replace('\n',' ')},label=uiString(R.string.work_workflow_name))
                },confirmButton={WorkbenchButton({
                    change{
                        if(create)shelf.create(FlowSpec(name.trim(),emptyList()))
                        else if(flow!=null && run==null)shelf.save(flow.copy(spec=flow.spec.copy(name=name.trim())))
                        close()
                    }
                },enabled=name.isNotBlank()){Text(if(create)uiString(R.string.work_create) else uiString(R.string.work_save))}},
                    dismissButton={WorkbenchButton(close){Text(uiString(R.string.work_cancel))}})
            }
            FlowSheet.Bind,FlowSheet.Unbind -> if(flow!=null){
                val target=if(request==FlowSheet.Unbind)flow.id else thread
                val title=if(target==flow.id)uiString(R.string.work_use_a_separate_chat) else uiString(R.string.work_link_current_chat)
                WorkspaceDialog(close,title,text={
                    Text(uiString(R.string.work_future_runs_use_the_selected_chat)+
                        if(flow.schedule.kind!="off")uiString(R.string.work_automatic_triggers_pause_until_re_enabled) else "")
                },confirmButton={WorkbenchButton({
                    manage(flow.copy(thread=target,report=null),FlowSchedule())
                },enabled=ready && run==null && !pending){Text(uiString(R.string.work_confirm))}},
                    dismissButton={WorkbenchButton(close){Text(uiString(R.string.work_cancel))}})
            }
            FlowSheet.Delete -> if(flow!=null)WorkspaceDialog(close,uiString(R.string.work_delete_workflow),text={
                Text(uiString(R.string.work_delete_and_its_triggers_chat_history, flow.spec.name))
            },confirmButton={WorkbenchButton({manage(flow,FlowSchedule(),delete=true)},enabled=!pending){Text(uiString(R.string.work_delete))}},
                dismissButton={WorkbenchButton(close){Text(uiString(R.string.work_cancel))}})
            FlowSheet.Launchers -> if(flow!=null)FlowLauncherDialog(shelf.project,flow,close)
            FlowSheet.Schedule -> if(flow!=null)FlowScheduleDialog(flow,shelf,close){manage(flow,it)}
            FlowSheet.Generate,FlowSheet.Dsl,FlowSheet.Import -> FlowSourceDialog(
                if(request==FlowSheet.Dsl)flow?.spec else null,request==FlowSheet.Generate,model,
                generate={FlowModel(ctx,session).generate(it)},dismiss=close,modelSettings={close();openModel()}){spec->
                    if(request==FlowSheet.Dsl)update(spec) else shelf.create(spec)
                    close()
                }
        }
    }
}

@Composable private fun FlowOverview(flow:SavedFlow,run:FlowLive?,model:String,phase:String,current:Boolean,ready:Boolean,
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
                        "success" -> uiString(R.string.work_workflow_completed)
                        "running" -> uiString(R.string.work_workflow_in_progress)
                        "stopped" -> uiString(R.string.work_stopped_state)
                        "interrupted" -> uiString(R.string.work_interrupted)
                        "failed" -> uiString(R.string.work_workflow_failed)
                        else -> if(flow.thread==flow.id)uiString(R.string.work_dedicated_chat) else uiString(R.string.work_ready)
                    },style=workspaceTitle(),color=accent)
                    val detail=when{
                        run!=null -> uiString(R.string.work_workflow_message, run.sent.coerceAtLeast(1), phase.ifBlank {run.detail})
                        stamp!=null -> (if(stamp.timed)uiString(R.string.work_scheduled) else "")+DateTimeFormatter.ofPattern("MM/dd HH:mm")
                            .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(stamp.time))+" · "+uiString(R.string.work_message_count, stamp.sent)
                        else -> model
                    }
                    Text(detail,style=workspaceMeta(),maxLines=1,overflow=TextOverflow.Ellipsis,color=colors.onSurfaceVariant)
                }
                Spacer(Modifier.width(6.dp))
                WorkbenchButton({if(run!=null)run.stop() else play()},enabled=run!=null || ready,emphasis=WorkbenchEmphasis.Primary){
                    Glyph(if(run!=null)"stop" else "play",16);Spacer(Modifier.width(5.dp));Text(if(run!=null)uiString(R.string.work_stop) else uiString(R.string.work_run))
                }
            }
            if(run==null && stamp!=null && stamp.state!="success"){
                Text(workReport(workError(stamp.message)),Modifier.padding(top=10.dp).clickable(onClick=chat),style=workspaceBody(),color=accent,maxLines=4,overflow=TextOverflow.Ellipsis)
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
                FlowShortcut("flowClock",if(flow.schedule.kind=="off")uiString(R.string.work_trigger) else flow.schedule.displayLabel(),uiString(R.string.work_trigger_type),schedule,run==null)
                FlowShortcut("chat",if(flow.thread==flow.id)uiString(R.string.work_chat_label) else if(current)uiString(R.string.work_current_chat) else uiString(R.string.work_linked_chat_label),uiString(R.string.work_open_workflow_chat),chat)
                FlowShortcut("skill",uiString(R.string.work_ai_generation),uiString(R.string.work_generate_workflow_with_ai),generate,run==null)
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
    val current=run?.takeIf {it.timed || inside}
    ChatSlot(current){active->
        val accent=MaterialTheme.colorScheme.primary
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp)
            .clip(RoundedCornerShape(18.dp)).background(accent.copy(alpha=.09f))
            .clickable {open(active)}.heightIn(min=44.dp).padding(start=14.dp,end=6.dp),
            verticalAlignment=Alignment.CenterVertically){
            Glyph(if(active.timed)"flowClock" else "workflow",18,tint=accent)
            Spacer(Modifier.width(10.dp))
            val round=uiString(R.string.work_turn_number, active.sent.coerceAtLeast(1))
            Text(when{
                inside -> round+" · "+active.detail
                !active.timed -> uiString(R.string.work_workflow)+round
                active.pending!=null -> uiString(R.string.work_scheduled_tap_to_resume)
                else -> uiString(R.string.work_scheduled_prefix)+round
            },modifier=Modifier.weight(1f),color=accent,style=workspaceBody(),maxLines=1,overflow=TextOverflow.Ellipsis)
            ActionIcon("stop",if(active.timed)uiString(R.string.work_stop_scheduled_run) else uiString(R.string.work_stop_workflow)){active.stop()}
        }
    }
}
