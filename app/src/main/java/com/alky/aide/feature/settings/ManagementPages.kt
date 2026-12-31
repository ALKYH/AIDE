package com.alky.aide

import com.alky.aide.engine.FileSignal
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskRecord
import com.alky.aide.engine.TaskStage
import com.alky.aide.engine.WorkEvent

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*

internal class TaskNavigation(val editable:Boolean,val resume:(TurnRecovery)->Unit,val open:(String)->Unit,val workflow:(String)->Unit,val file:(String)->Unit,val reload:suspend ()->Unit)
internal val LocalTaskNavigation=staticCompositionLocalOf<TaskNavigation?> {null}

private fun ToolFamily.title()=uiString(when(name){
    "filesystem"->R.string.pref_family_filesystem
    "media"->R.string.pref_family_media
    "python"->R.string.pref_family_python
    "shell"->R.string.pref_family_shell
    "git"->R.string.pref_family_git
    "build"->R.string.pref_family_build
    "artifact"->R.string.pref_family_artifact
    "sandbox"->R.string.pref_family_sandbox
    "operate_phone"->R.string.pref_family_operate_phone
    "knowledge"->R.string.pref_family_knowledge
    "create_workflow"->R.string.pref_family_create_workflow
    "interaction"->R.string.pref_family_interaction
    else->error("Unknown tool family")
})

@Composable internal fun ToolCatalogPage(ws:Workspace,back:()->Unit){
    var search by remember {mutableStateOf("")}
    var selected by remember {mutableStateOf("")}
    var extensions by remember(ws){mutableStateOf<List<PythonAction>>(emptyList())}
    val settings=ws.context.getSharedPreferences("studio",0)
    val denied by pref(settings,"agentDeniedTools","")
    var epoch by remember(ws){mutableIntStateOf(0)}
    LaunchedEffect(ws,epoch){
        extensions=AgentPython(ws.context,ws.projectId).storage {it.tools()}
    }
    var expanded by remember {mutableStateOf("")}
    var legacy by pref(settings,legacyFamiliesKey,"")
    val fallback=remember(legacy){legacy.split(',').filter(String::isNotBlank).toSet()}
    fun setLegacy(key:String,use:Boolean){
        legacy=(if(use)fallback+key else fallback-key).sorted().joinToString(",")
    }
    val filtered=remember(search,Locale.getDefault()){
        ToolFamilies.all.mapNotNull {family->
            val match=family.title().contains(search,true) || family.name.contains(search,true)
            val tools=family.ids.map(ToolRegistry.catalog::getValue).filter {
                val meta=it.descriptor
                match || meta.id.contains(search,true) || chatLabel(meta.label).contains(search,true) ||
                    family.branches.any {b->b.legacyId==meta.id && b.label.contains(search,true)}
            }
            if(tools.isEmpty())null else family to tools
        }
    }
    SettingsPageLayout(toolCatalogPage,back){
        SettingsForm {AideInput(search,{search=it},label=uiString(R.string.pref_search_by_name_or_tool_id))}
        if(search.isBlank()){
            ToolPackageActions(ws){epoch++}
            SettingsSection(uiString(R.string.pref_family_protocol)){
                SettingsSwitch(uiString(R.string.pref_family_legacy),"*" in fallback,
                    summary=uiString(R.string.pref_family_summary)){setLegacy("*",it)}
            }
        }
        val custom=extensions.filter {it.name.contains(search,true) || it.description.contains(search,true)}
        if(custom.isNotEmpty())SettingsSection(uiString(R.string.pref_project_tools)){
            custom.forEach {item->SettingsInfo(item.name,(if(item.enabled)uiString(R.string.pref_enabled) else uiString(R.string.pref_disabled))+" · "+item.description)}
        }
        if(filtered.isEmpty() && custom.isEmpty())SettingsInfo(uiString(R.string.pref_no_matching_tools_727),uiString(R.string.pref_try_another_search))
        if(filtered.isNotEmpty())SettingsSection(uiString(R.string.pref_tool_permissions)){
            filtered.forEach {(family,tools)->
                val count=family.ids.count {ToolRegistry.enabled(it,denied)}
                val state=uiString(when(count){
                    0->R.string.pref_family_none
                    family.ids.size->R.string.pref_family_all
                    else->R.string.pref_family_some
                })
                val open=search.isNotBlank() || expanded==family.name
                SettingsAction(family.title()+"   "+count+" / "+family.ids.size,family.name+" · "+state,search.isBlank()){
                    expanded=if(open)"" else family.name
                    selected=""
                }
                PanelExpansion(open){
                    Column(Modifier.padding(start=12.dp)){
                        if(!family.single && "*" !in fallback){
                            SettingsSwitch(uiString(R.string.pref_family_fallback),family.name in fallback){
                                setLegacy(family.name,it)
                            }
                        }
                        tools.forEach {tool->
                            val meta=tool.descriptor
                            val disabled=meta.id in denied.split(',')
                            val actions=family.branches.filter {it.legacyId==meta.id}.joinToString(" / "){it.label}
                            val label=if(family.single)meta.id else actions+" · "+meta.id
                            val dependency=!disabled && !ToolRegistry.enabled(meta.id,denied)
                            SettingsAction(chatLabel(meta.label),label+when {disabled->uiString(R.string.pref_disabled_729);dependency->uiString(R.string.pref_dependency_disabled);else->""}){
                                selected=if(selected==meta.id)"" else meta.id
                            }
                            PanelExpansion(selected==meta.id){
                                Column {
                                    val args=tool.parameters.optJSONObject("properties")?.keys()?.asSequence()?.joinToString().orEmpty()
                                    val runtime=if(tool.id in pythonActions || tool.id==pythonTool)uiString(R.string.pref_python_configured_engine) else prefLabel(RuntimeKind.resolve(tool.id){RuntimeKind.MICRO}.title)
                                    SettingsInfo(uiString(R.string.pref_runtimes),runtime)
                                    SettingsInfo(uiString(R.string.pref_parameters),args.ifBlank {uiString(R.string.pref_no_parameters)})
                                    if(toolDependencies[meta.id]!=null)SettingsInfo(uiString(R.string.pref_dependencies),toolDependencies.getValue(meta.id).joinToString())
                                    SettingsInfo(uiString(R.string.pref_scope_735),tool.policy?.risk?.let(::chatLabel) ?: uiString(R.string.pref_subject_to_current_grants_mode_and))
                                    if(tool.policy!=null)SettingsSwitch(uiString(R.string.pref_allow_assistant_access),!disabled,
                                        summary=uiString(R.string.pref_model_workspace_and_approval_rules_still)){enabled->
                                        val list=settings.getString("agentDeniedTools","").orEmpty().split(',').filter {it.isNotBlank()}.toMutableSet()
                                        if(enabled)list.remove(meta.id)else list.add(meta.id)
                                        settings.edit().putString("agentDeniedTools",list.joinToString(",")).apply()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val TaskStage.label get()=when(this){
    TaskStage.Queued->uiString(R.string.pref_queued)
    TaskStage.Running->uiString(R.string.pref_running_740)
    TaskStage.WaitingApproval->uiString(R.string.pref_waiting_for_approval)
    TaskStage.WaitingInput->uiString(R.string.pref_waiting_for_input)
    TaskStage.Paused->uiString(R.string.pref_pause_requested)
    TaskStage.Completed->uiString(R.string.pref_completed)
    TaskStage.Failed->uiString(R.string.pref_failed)
    TaskStage.Cancelled->uiString(R.string.pref_stopped)
    TaskStage.Interrupted->uiString(R.string.pref_interrupted)
}

@Composable internal fun TaskHistoryPage(ws:Workspace,back:()->Unit){
    val nav=LocalTaskNavigation.current
    var history by remember(ws){mutableStateOf<List<TaskRecord>?>(null)}
    var expanded by remember(ws){mutableStateOf("")}
    var confirm by remember(ws){mutableStateOf<TaskRecord?>(null)}
    var continuation by remember(ws){mutableStateOf<TurnRecovery?>(null)}
    var result by remember(ws){mutableStateOf("")}
    var restoring by remember(ws){mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val format=remember {SimpleDateFormat("MM-dd HH:mm:ss",Locale.getDefault())}
    var query by remember(ws){mutableStateOf("")}
    LaunchedEffect(ws,query){
        if(query.isNotBlank())delay(200)
        TaskLedger.revision.collect {
            history=TaskLedger.history(ws.context,ws.projectId,query)
            delay(180)
        }
    }
    SettingsPageFrame(taskHistoryPage,back){area->
        LazyColumn(area.padding(bottom=LocalDockInset.current),contentPadding=PaddingValues(start=16.dp,end=16.dp,top=10.dp,bottom=16.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            item("search"){SettingsForm {AideInput(query,{query=it.take(512)},label=uiString(R.string.pref_search_paths_workflows_or_tool_ids))}}
            if(result.isNotBlank())item {SettingsCard {SettingsInfo(uiString(R.string.pref_undo_result),result)}}
            if(history?.isEmpty()==true)item {SettingsCard {if(query.isBlank())SettingsInfo(uiString(R.string.pref_no_tasks),uiString(R.string.pref_chat_workflow_and_tool_runs_appear)) else SettingsInfo(uiString(R.string.pref_no_matching_records),uiString(R.string.pref_try_part_of_a_path_or))}}
            items(history.orEmpty(),key={it.context.taskId}){row->
                val id=row.context.taskId
                val owner=row.context
                val title=when(row.kind){
                    TaskKind.Tool->reviewTool(row.name)?.title?.let(::chatLabel) ?: row.name
                    TaskKind.Conversation->uiString(R.string.pref_chat)+row.name
                    TaskKind.Workflow->uiString(R.string.pref_workflow)+row.name
                    else->row.name
                }
                SettingsCard {
                    SettingsAction(title,row.stage.label+" · "+format.format(Date(row.started))+
                        (if(owner.background)uiString(R.string.pref_background) else "")+if(row.changes>0)" · "+row.changes+uiString(R.string.pref_changes) else ""){
                        expanded=if(expanded==id)"" else id
                    }
                    PanelExpansion(expanded==id){
                        Column {
                            var files by remember {mutableStateOf<List<WorkEvent>>(emptyList())}
                            LaunchedEffect(id,row.changes){files=TaskLedger.files(ws.context,id)}
                            var log by remember {mutableStateOf<List<Pair<TaskStage,Long>>>(emptyList())}
                            var fileLimit by remember(id){mutableIntStateOf(16)}
                            LaunchedEffect(id,row.stage){log=TaskLedger.log(ws.context,id)}
                            val duration=(row.updated-row.started).coerceAtLeast(0)
                            if(row.stage.terminal)SettingsInfo(uiString(R.string.pref_duration),duration.toString()+uiString(R.string.pref_ms_wrote)+row.bytes+" B")
                            if(row.kind==TaskKind.Conversation && row.stage.terminal && row.stage!=TaskStage.Completed &&
                                nav!=null && owner.workflowId.isEmpty()){
                                val checkpoint by produceState<TurnCheckpoint?>(null,id,row.stage){
                                    value=TaskLedger.bookmark(ws.context,id)
                                }
                                checkpoint?.let {point->
                                    SettingsAction(uiString(R.string.resume_action),
                                        uiString(R.string.resume_stats,point.sent,point.ok,point.failed),nav.editable && !restoring){
                                        restoring=true
                                        scope.launch {
                                            try{
                                                continuation=TurnRecovery.restore(ws.context,row)
                                            }catch(e:CancellationException){throw e}
                                            catch(_:Exception){result=uiString(R.string.resume_changed)}
                                            finally{restoring=false}
                                        }
                                    }
                                }
                            }
                            if(row.kind==TaskKind.Tool){
                                val source=history?.firstOrNull {it.context.taskId==row.parent}
                                SettingsInfo(uiString(R.string.pref_source),listOfNotNull(source?.name,row.name).joinToString(" · "))
                            }
                            if(owner.workflowId.isNotEmpty() && row.kind!=TaskKind.Workflow)
                                SettingsInfo(uiString(R.string.pref_workflow_761),history?.find {it.context.taskId==owner.runId}?.name ?: owner.workflowId)
                            if(!row.stage.terminal && row.kind in setOf(TaskKind.Workflow,TaskKind.Conversation)){
                                if(row.stage==TaskStage.Paused) SettingsAction(uiString(R.string.pref_resume)){TaskLedger.resume(id)}
                                else SettingsAction(uiString(R.string.pref_pause),uiString(R.string.pref_pause_before_the_next_request_tool),row.stage==TaskStage.Running){TaskLedger.pause(id)}
                            }
                            if(!row.stage.terminal)SettingsAction(uiString(R.string.pref_stop_task),if(row.kind==TaskKind.Tool)uiString(R.string.pref_also_stops_the_current_turn) else uiString(R.string.pref_also_stops_subtasks)){TaskLedger.cancel(id)}
                            if(nav!=null && owner.conversationId.isNotBlank())SettingsAction(uiString(R.string.pref_open_linked_chat)){nav.open(owner.conversationId)}
                            if(nav!=null && owner.workflowId.isNotBlank())SettingsAction(uiString(R.string.pref_view_workflow),uiString(R.string.pref_review_progress_edit_or_rerun)){nav.workflow(owner.workflowId)}
                            if(log.isNotEmpty())SettingsInfo(uiString(R.string.pref_activity_log),log.joinToString("\n"){(stage,time)->format.format(Date(time))+" · "+stage.label})
                            if(row.stage==TaskStage.Interrupted)SettingsInfo(uiString(R.string.pref_previous_run_interrupted),uiString(R.string.pref_review_changes_before_continuing_actions_are))
                            files.take(fileLimit).forEach {file->
                                val detail=when(file.signal){FileSignal.Created->uiString(R.string.pref_created);FileSignal.Modified->uiString(R.string.pref_modified);FileSignal.Removed->uiString(R.string.pref_deleted)}+" · "+file.bytes+" B"
                                if(file.signal==FileSignal.Removed || nav==null)SettingsInfo(file.path,detail)
                                else SettingsAction(file.path,detail,enabled=nav.editable){nav.file(file.path)}
                            }
                            if(files.size>fileLimit)SettingsAction(uiString(R.string.pref_more_files),uiString(R.string.pref_remaining)+(files.size-fileLimit)+uiString(R.string.pref_items)){fileLimit+=32}
                            if(row.changes>0 && row.stage.terminal && owner.conversationId.isNotEmpty()){
                                SettingsAction(uiString(R.string.pref_undo_file_changes),uiString(R.string.pref_keeps_later_manual_edits_and_external),nav?.editable==true && !restoring){confirm=row}
                            }
                        }
                    }
                }
            }
        }
    }
    DialogRequest(continuation){item->
        WorkspaceDialog({continuation=null},uiString(R.string.resume_action),text={
            Text(listOfNotNull(item.objective.take(180),
                item.next.firstOrNull()?.let {uiString(R.string.resume_plan,it.take(100))},
                uiString(R.string.resume_note),
                if(item.saved.pending.isNotBlank())uiString(R.string.resume_uncertain,item.saved.pending) else null,
                if(item.saved.files)uiString(R.string.resume_files) else null).joinToString("\n\n"))
        },confirmButton={WorkbenchButton({
            continuation=null
            nav?.resume?.invoke(item)
        },enabled=nav?.editable==true){Text(uiString(R.string.resume_prepare))}},
            dismissButton={WorkbenchButton({continuation=null}){Text(uiString(R.string.pref_cancel))}})
    }
    DialogRequest(confirm){task->
        WorkspaceDialog({confirm=null},uiString(R.string.pref_undo_file_changes),text={
            Text(uiString(R.string.pref_restore_workspace_files_unless_they_changed))
        },confirmButton={WorkbenchButton({
            confirm=null
            restoring=true
            scope.launch {
                try{
                    check(nav?.editable==true){uiString(R.string.pref_save_files_and_stop_active_tasks)}
                    val count=TaskLedger.undo(ws,task)
                    result=if(count>0)uiString(R.string.pref_restored)+count+uiString(R.string.pref_items) else uiString(R.string.pref_no_changes_to_restore)
                    nav?.reload?.invoke()
                }catch(e:CancellationException){throw e}
                catch(e:Exception){result=e.localizedMessage ?: uiString(R.string.pref_undo_failed)}
                finally{restoring=false}
            }
        }){Text(uiString(R.string.pref_undo))}},dismissButton={WorkbenchButton({confirm=null}){Text(uiString(R.string.pref_cancel))}})
    }
}
