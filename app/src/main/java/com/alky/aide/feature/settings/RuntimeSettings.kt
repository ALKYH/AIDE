package com.alky.aide

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun runtimeSize(bytes:Long):String = when {
    bytes<1024 -> "$bytes B"
    bytes<1048576 -> "%.1f KiB".format(Locale.ROOT,bytes/1024.0)
    else -> "%.1f MiB".format(Locale.ROOT,bytes/1048576.0)
}

private val categories=listOf(
    R.string.pref_scripts_and_terminals to listOf(RuntimeKind.CPYTHON,RuntimeKind.MICRO,RuntimeKind.BASH,RuntimeKind.EXTERNAL),
    R.string.pref_models_and_devices to listOf(RuntimeKind.NATIVE,RuntimeKind.CODEX,RuntimeKind.PHONE,RuntimeKind.SYSTEM),
    R.string.pref_build_and_remote to listOf(RuntimeKind.GRADLE,RuntimeKind.REMOTE)
)

@Composable internal fun RuntimeSettings(ws:Workspace,go:(String)->Unit){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var refresh by remember {mutableIntStateOf(0)}
    DisposableEffect(lifecycle){
        val listener=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_RESUME)refresh++}
        lifecycle.addObserver(listener)
        onDispose {lifecycle.removeObserver(listener)}
    }
    val codex by CodexRuntime.status.collectAsState()
    val bash by TermuxRuntime.status.collectAsState()
    val active by RuntimeRegistry.active.collectAsState()
    val prefs=remember(ws){ws.context.getSharedPreferences("studio",0)}
    val python by pref(prefs,"pythonEngine","自动")
    val guide=remember(ws){ws.context.getSharedPreferences("first-run",0)}
    val env by pref(guide,"envState","")
    val rows=remember(ws){mutableStateMapOf<RuntimeKind,RuntimeStatus>()}
    var checking by remember {mutableStateOf(false)}
    LaunchedEffect(ws,refresh,env,codex?.busy,bash?.busy){
        checking=true
        try{
            kotlinx.coroutines.coroutineScope {
                RuntimeKind.entries.forEach {kind->launch {
                    rows[kind]=RuntimeRegistry.inspect(ws.context,ws.projectId,kind)
                }}
            }
        }finally{checking=false}
    }
    val ready=rows.count {it.value.health==RuntimeHealth.Ready}
    val running=active.count {it.project==ws.projectId}
    SettingsCard {
        SettingsAction(if(checking)uiString(R.string.pref_checking_runtimes) else "$ready / "+RuntimeKind.entries.size+uiString(R.string.pref_ready),
            uiString(R.string.pref_python_tap_to_recheck, prefLabel(python)),enabled=!checking){refresh++}
        if(running>0)SettingsLink("flowClock",uiString(R.string.pref_active_tasks, running),uiString(R.string.pref_view_progress_or_stop_tasks)){go(taskHistoryPage)}
    }
    for((title,items) in categories){
        SettingsSection(uiString(title)){
            items.forEach {kind->
                val row=rows[kind]
                val status=when(kind){
                    RuntimeKind.CODEX->codex
                    RuntimeKind.BASH->bash
                    else->null
                }
                val text=when {
                    status?.busy==true -> status.label
                    row==null -> uiString(R.string.pref_checking_912)
                    else -> prefLabel(row.health.title)+" · "+row.detail+if(row.managedBytes>0){
                        when(kind){
                            RuntimeKind.CPYTHON->uiString(R.string.pref_extensions)
                            RuntimeKind.MICRO->uiString(R.string.pref_project_data)
                            else->uiString(R.string.pref_libraries)
                        }+runtimeSize(row.managedBytes)
                    }else ""
                }
                SettingsLink(kind.icon,prefLabel(kind.title),text){go(kind.page)}
            }
        }
    }
    SettingsSection(uiString(R.string.pref_maintenance)){
        SettingsLink("settings",prefLabel(pythonGroup),uiString(R.string.pref_interpreter_limits_and_environment)){go(pythonGroup)}
        SettingsLink("release",prefLabel(extensionToolsPage),uiString(R.string.pref_project_tools_shared_libraries_and_downloads)){go(extensionToolsPage)}
        SettingsLink("files",uiString(R.string.pref_storage_cleanup),uiString(R.string.pref_manage_downloads_and_build_cache)){go("环境空间清理")}
    }
}

@Composable internal fun CodexLibrarySettings(go:(String)->Unit){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val bundled=remember(context){codexPackaged(context)}
    val progress by CodexRuntime.status.collectAsState()
    val tasks by RuntimeRegistry.active.collectAsState()
    val inUse=tasks.any {it.kind==RuntimeKind.CODEX}
    var busy by remember {mutableStateOf(false)}
    var confirm by remember {mutableStateOf(false)}
    var feedback by remember {mutableStateOf("")}
    var check by remember {mutableIntStateOf(0)}
    var inventory by remember {mutableStateOf<RuntimeStatus?>(null)}
    var download by remember {mutableStateOf<CodexPack?>(null)}
    var offline by remember {mutableStateOf<CodexPack?>(null)}
    var removable by remember {mutableStateOf(false)}
    LaunchedEffect(context,check,progress?.busy){
        if(progress?.busy==true)return@LaunchedEffect
        inventory=RuntimeRegistry.inspect(context,"default",RuntimeKind.CODEX)
        if(!bundled){
            try{
                val packs=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val current=CodexRuntime.downloadPack(context)
                    val manual=CodexRuntime.offlinePack(context)
                    Triple(current,manual,CodexRuntime.catalogs(context).any {CodexRuntime.installed(context,it)})
                }
                download=packs.first
                offline=packs.second
                removable=packs.third
            }catch(e:CancellationException){throw e}
            catch(e:Exception){feedback=uiString(R.string.pref_cannot_read_local_engine_manifest)}
        }
    }
    val canChange=!inUse && !busy && progress?.busy!=true && !bundled
    fun perform(operation:RuntimeOperation,source:Uri?=null){
        if(!canChange)return
        busy=true
        feedback=""
        scope.launch {
            try{feedback=RuntimeRegistry.manage(context,RuntimeKind.CODEX,operation,source).message}
            catch(e:CancellationException){throw e}
            catch(e:Exception){feedback=e.localizedMessage ?: uiString(R.string.pref_engine_maintenance_failed)}
            finally{busy=false;check++}
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)perform(RuntimeOperation.Import,uri)
    }
    SettingsSection(uiString(R.string.pref_local_runtime)){
        val state=inventory
        val summary=when {
            inUse->uiString(R.string.pref_wait_for_tasks_to_finish)
            progress?.busy==true->progress?.let {it.label+if(it.total>0)" · "+runtimeSize(it.received)+" / "+runtimeSize(it.total) else ""}.orEmpty()
            state==null->uiString(R.string.pref_checking_912)
            else->prefLabel(state.health.title)+" · "+state.detail+if(state.managedBytes>0)" · "+runtimeSize(state.managedBytes) else ""
        }
        SettingsInfo("Codex",summary,"tiles")
        if(!bundled){
            download?.let {pack->
                val local=remember(context){context.includesExtensions()}
                val source=if(local)offline ?: pack else pack
                if(state?.health!=RuntimeHealth.Ready)SettingsAction(uiString(if(local)R.string.aide_deploy else R.string.pref_download_engine),
                    source.tag+" · "+runtimeSize(source.archive.size),canChange){perform(RuntimeOperation.Install)}
                else if(pack.release!=null && state.detail!=pack.tag)
                    SettingsAction(uiString(R.string.pref_update),
                        uiString(R.string.pref_native_goals_mib,pack.tag,pack.archive.size/1048576),canChange){
                        perform(RuntimeOperation.Update)
                    }
            }
            offline?.let {pack->SettingsAction(uiString(R.string.pref_import_offline_engine),pack.archive.name,canChange){
                runCatching {picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}
                    .onFailure {feedback=uiString(R.string.pref_cannot_open_the_system_file_picker)}
            }}
            if(removable)SettingsAction(uiString(R.string.pref_remove_downloaded_engine),uiString(R.string.pref_keep_chats_models_and_project_data),canChange){confirm=true}
        }
        if(feedback.isNotBlank())SettingsInfo(uiString(R.string.pref_result_926),feedback)
    }
    SettingsSection(uiString(R.string.pref_configuration_927)){
        SettingsLink("model",uiString(R.string.pref_model_services),uiString(R.string.pref_choose_native_or_codex_and_test)){go("模型服务")}
    }
    DialogWhen(confirm){WorkspaceDialog({confirm=false},uiString(R.string.pref_remove_downloaded_codex_engine),
        text={Text(uiString(R.string.pref_remove_downloaded_or_imported_binaries_for))},
        confirmButton={WorkbenchButton({confirm=false;perform(RuntimeOperation.Remove)},enabled=canChange){Text(uiString(R.string.pref_remove))}},
        dismissButton={WorkbenchButton({confirm=false}){Text(uiString(R.string.pref_cancel))}})}
}
