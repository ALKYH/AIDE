package com.alky.aide

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

private enum class PackageMode { Try, Edit, Import, Restore }
private data class PackageDraft(val item:PythonToolPackage,val old:ToolVersions?,val mode:PackageMode)
private fun Set<String>.scopeSummary()=listOfNotNull(
    uiString(R.string.pref_read).takeIf {"file.read" in this},uiString(R.string.pref_write).takeIf {"file.write" in this}
).joinToString("、").ifEmpty {uiString(R.string.pref_no_file_access)}

@Composable internal fun PythonToolPackages(project:String,refresh:Int=0,onChanged:()->Unit){
    val ctx=LocalContext.current
    val engine=remember(ctx,project){AgentPython(ctx,project)}
    val scope=rememberCoroutineScope()
    var message by remember(project){mutableStateOf("")}
    var busy by remember(project){mutableStateOf(false)}
    var revision by remember(project){mutableIntStateOf(0)}
    var list by remember(project){mutableStateOf<List<ToolVersions>>(emptyList())}
    var expanded by remember(project){mutableStateOf(false)}
    var open by remember(project){mutableStateOf("")}
    var export by remember(project){mutableStateOf<PythonToolPackage?>(null)}
    var clear by remember(project){mutableStateOf<ToolVersions?>(null)}
    var draft by remember(project){mutableStateOf<PackageDraft?>(null)}

    fun changed(){
        revision++
        onChanged()
    }
    LaunchedEffect(project,refresh,revision){
        try{list=engine.storage {it.versions()}}
        catch(cancelled:CancellationException){throw cancelled}
        catch(e:Exception){message=e.localizedMessage ?: uiString(R.string.pref_cannot_read_tool_manifest)}
    }
    fun perform(task:suspend ()->Unit) {
        if(busy)return
        busy=true
        message=""
        scope.launch {
            try{task()}
            catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){message=e.localizedMessage?.take(320) ?: uiString(R.string.pref_package_operation_failed)}
            finally{busy=false}
        }
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)perform{
            require(uri.scheme=="content"){uiString(R.string.pref_use_the_system_file_picker)}
            val item=withContext(Dispatchers.IO){
                checkNotNull(ctx.contentResolver.openInputStream(uri)){uiString(R.string.pref_cannot_read_the_selected_file)}.use(ToolArchive::parse)
            }
            val old=engine.storage {files->files.versions().find {it.current.action.name==item.action.name}}
            check(old==null || item.newerThan(old.current)){uiString(R.string.pref_already_installed_select_a_version_above)+old?.current?.version+uiString(R.string.pref_fragment_795)}
            draft=PackageDraft(item,old,PackageMode.Import)
        }
    }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        val selected=export
        export=null
        if(uri!=null)perform{
            require(uri.scheme=="content"){uiString(R.string.pref_use_the_system_file_picker)}
            checkNotNull(selected){uiString(R.string.pref_export_interrupted_retry)}
            withContext(Dispatchers.IO){
                val data=ToolArchive.export(selected)
                checkNotNull(ctx.contentResolver.openOutputStream(uri,"wt")){uiString(R.string.pref_cannot_write_file)}.use {it.write(data)}
            }
            message=uiString(R.string.pref_exported_798)+selected.action.name+" · "+selected.version
        }
    }
    SettingsSection(uiString(R.string.pref_tool_packages)){
        SettingsAction(uiString(R.string.pref_import_or_update_package),uiString(R.string.pref_zip_review_source_and_access_then),!busy){
            runCatching {pick.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}
                .onFailure {message=uiString(R.string.pref_cannot_open_the_system_file_picker)}
        }
        if(list.isNotEmpty()){
            SettingsAction(if(expanded)uiString(R.string.pref_collapse_versions) else uiString(R.string.pref_trials_and_versions),
                list.size.toString()+uiString(R.string.pref_tools_access_rollback_and_export),!busy){expanded=!expanded}
            PanelExpansion(expanded){
                Column {
                    list.forEach {row->
                        val item=row.current
                        val name=item.action.name
                        SettingsAction(name,item.version+" · "+item.permissions.scopeSummary()+
                            if(item.action.enabled)"" else uiString(R.string.pref_disabled_729),!busy){
                            open=if(open==name)"" else name
                        }
                        PanelExpansion(open==name){
                            Column {
                                SettingsAction(uiString(R.string.pref_manual_trial),uiString(R.string.pref_enter_any_json_object_for_an),!busy){
                                    draft=PackageDraft(item.copy(fixtures=emptyMap()),row,PackageMode.Try)
                                }
                                SettingsAction(uiString(R.string.pref_edit_manifest),uiString(R.string.pref_edit_access_dependencies_version_and_description),!busy){
                                    draft=PackageDraft(item,row,PackageMode.Edit)
                                }
                                SettingsAction(uiString(R.string.pref_export_current_version),uiString(R.string.pref_includes_code_description_and_test_data),!busy){
                                    export=item
                                    runCatching{save.launch(name+"-"+item.version+".zip")}
                                        .onFailure {export=null;message=uiString(R.string.pref_cannot_open_the_system_file_picker)}
                                }
                                row.history.forEach {previous->
                                    SettingsAction(uiString(R.string.pref_restore_811)+previous.version,uiString(R.string.pref_last_3_versions_review_and_retest),!busy){
                                        runCatching {draft=PackageDraft(row.restore(previous),row,PackageMode.Restore)}
                                            .onFailure {message=uiString(R.string.pref_cannot_create_version)}
                                    }
                                }
                                if(row.history.isNotEmpty())SettingsAction(uiString(R.string.pref_clear_version_history),enabled=!busy){clear=row}
                            }
                        }
                    }
                }
            }
        }
        if(message.isNotBlank())SettingsInfo(uiString(R.string.pref_result),message)
    }
    DialogRequest(clear){row->
        WorkspaceDialog({clear=null},uiString(R.string.pref_clear_version_history_815),
            text={Text(uiString(R.string.pref_keep_the_current_version_of)+row.current.action.name+uiString(R.string.pref_removed_versions_cannot_be_restored))},
            confirmButton={WorkbenchButton({
                clear=null
                perform{
                    engine.storage {it.clearVersions(row)}
                    message=uiString(R.string.pref_version_history_cleared)
                    changed()
                }
            }){Text(uiString(R.string.pref_clear_819))}},
            dismissButton={WorkbenchButton({clear=null}){Text(uiString(R.string.pref_cancel))}})
    }
    DialogRequest(draft){request->
        key(request){PackageReview(project,request,{draft=null}){
            draft=null
            message=uiString(R.string.pref_saved_510)+request.item.action.name
            changed()
        }}
    }
}

@Composable private fun PackageReview(project:String,draft:PackageDraft,dismiss:()->Unit,saved:()->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val gate=LocalReviewGate.current ?: remember(ctx){ToolReviewGate(ctx.getSharedPreferences("studio",0))}
    val item=draft.item
    val action=item.action
    val editing=draft.mode==PackageMode.Edit
    val writing=draft.mode!=PackageMode.Try
    var sample by remember {mutableStateOf(action.sample)}
    var version by remember {mutableStateOf(if(editing)runCatching {item.nextVersion()}.getOrDefault(item.version) else item.version)}
    var permissions by remember {mutableStateOf(item.permissions)}
    var readme by remember {mutableStateOf(item.readme)}
    var dependencies by remember {mutableStateOf(item.requirements)}
    var busy by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf("")}
    var result by remember {mutableStateOf<ToolPackageTrial?>(null)}
    var trial by remember {mutableStateOf<Job?>(null)}
    val scroll=rememberScrollState()
    val locked=busy || result!=null
    LaunchedEffect(result,error){if(error.isNotEmpty() || result!=null)scroll.scrollTo(0)}
    val title=when(draft.mode){
        PackageMode.Try->uiString(R.string.pref_try_tool)
        PackageMode.Edit->uiString(R.string.pref_edit_tool_manifest)
        PackageMode.Restore->uiString(R.string.pref_restore_as_new_version)
        PackageMode.Import->if(draft.old==null)uiString(R.string.pref_review_package) else uiString(R.string.pref_update_package)
    }
    WorkspaceDialog({if(!busy)dismiss()},title,text={
        Column(Modifier.heightIn(max=440.dp).verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            if(busy)Text(uiString(R.string.pref_working))
            result?.let {ticket->
                Text(uiString(R.string.pref_isolated_test_passed),style=MaterialTheme.typography.titleMedium)
                SelectionContainer{Text(ticket.output,style=MaterialTheme.typography.bodySmall,fontFamily=FontFamily.Monospace)}
            }
            Text(action.name+" · "+version,style=MaterialTheme.typography.titleMedium)
            Text(action.description)
            if(writing && draft.old!=null){
                Text(uiString(R.string.pref_current)+draft.old.current.version+" · "+draft.old.current.permissions.scopeSummary()+
                    if(draft.old.current.action.enabled)"" else uiString(R.string.pref_stays_disabled_after_update))
            }
            if(editing){
                AideInput(version,{version=it.take(23)},label=uiString(R.string.pref_new_version),enabled=!locked)
            }
            if(draft.mode==PackageMode.Import){
                Text(uiString(R.string.pref_only_import_trusted_packages_requested_access)+item.permissions.scopeSummary())
            }
            if(editing || draft.mode==PackageMode.Import){
                for((id,label) in listOf("file.read" to uiString(R.string.pref_read_files),"file.write" to uiString(R.string.pref_write_files))){
                    if(!editing && id !in item.permissions)continue
                    SettingsSwitch(label,id in permissions,!locked){enabled->
                        permissions=if(enabled)permissions+id else permissions-id
                    }
                }
            }
            Text(uiString(R.string.pref_file_access)+permissions.scopeSummary(),style=MaterialTheme.typography.titleSmall)
            Text(uiString(R.string.pref_permissions_limit_access_project_and_approval))
            if(!writing)AideInput(sample,{sample=it.take(2048)},label=uiString(R.string.pref_trial_input_json),maxLines=5,enabled=!locked)
            if(editing){
                AideInput(dependencies,{dependencies=it.take(2048)},label="requirements.txt",maxLines=5,enabled=!locked)
                AideInput(readme,{readme=it.take(16384)},label="README.md",maxLines=6,enabled=!locked)
            }else PackageText("requirements.txt",dependencies.ifBlank {uiString(R.string.pref_no_declared_dependencies)})
            PackageText("main.py",action.source)
            if(writing){
                PackageText("tests/sample.json",sample)
                for((id,json) in item.fixtures)PackageText("tests/$id.json",json)
            }
            if(!editing)PackageText("README.md",readme)
        }
    },confirmButton={
        WorkbenchButton({
            val tested=result
            if(tested!=null && !writing){result=null;return@WorkbenchButton}
            busy=true
            error=""
            val pending=scope.launch(start=CoroutineStart.LAZY) {
                try{
                    if(tested!=null){
                        tested.commit()
                        saved()
                    }else{
                        val next=item.copy(action=action.copy(sample=sample),version=version,
                            permissions=permissions,requirements=dependencies,readme=readme)
                        result=ToolPackageTrial.approved(ctx,project,gate,draft.old,next,writing)
                    }
                }catch(cancelled:CancellationException){
                    error=uiString(R.string.pref_test_stopped_no_changes_saved)
                    throw cancelled
                }catch(e:Exception){error=e.localizedMessage?.take(1200) ?: uiString(R.string.pref_trial_failed)}
                finally{trial=null;busy=false}
            }
            if(tested==null)trial=pending
            pending.start()
        },enabled=!busy){
            Text(when{
                result==null->uiString(R.string.pref_approve_and_test)
                !writing->uiString(R.string.pref_retry)
                draft.old==null->uiString(R.string.pref_register_tool)
                else->uiString(R.string.pref_save_new_version)
            })
        }
    },dismissButton={WorkbenchButton({if(busy)trial?.cancel() else dismiss()},enabled=!busy || trial!=null){
        Text(if(busy && trial!=null)uiString(R.string.pref_stop) else if(result!=null && !writing)uiString(R.string.pref_completed) else uiString(R.string.pref_cancel))
    }})
}

@Composable private fun PackageText(label:String,text:String) {
    Text(label,style=MaterialTheme.typography.titleSmall)
    SelectionContainer{Text(text,style=MaterialTheme.typography.bodySmall,fontFamily=FontFamily.Monospace)}
}
