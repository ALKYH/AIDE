package com.alky.aide

import android.content.SharedPreferences
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream

@Composable internal fun PythonPermission(settings: SharedPreferences) {
    var groups by pref(settings,"toolGroups",toolGroups.keys.joinToString(","))
    var denied by pref(settings,"agentDeniedTools","")
    SettingsSwitch(uiString(R.string.pref_allow_the_assistant_to_run_python),pythonGroup in groups.split(',') && pythonTool !in denied.split(','),
        summary=uiString(R.string.pref_tool_approval_rules_still_apply)){on->
        val enabled=groups.split(',').filter(String::isNotBlank).toMutableSet()
        if(on){enabled.add(pythonGroup);denied=denied.split(',').filter {it!=pythonTool}.joinToString(",")}else enabled.remove(pythonGroup)
        groups=enabled.joinToString(",")
    }
}

@Composable internal fun PythonSettings(settings:SharedPreferences,project:String,extensions:()->Unit) {
    val ctx=LocalContext.current
    val engine=remember(ctx,project){AgentPython(ctx,project)}
    val scope=rememberCoroutineScope()
    var persist by pref(settings,"pythonPersist","开")
    var heap by pref(settings,"pythonHeap","2")
    var quota by pref(settings,"pythonQuota","128")
    var timeout by pref(settings,"pythonTimeout","10")
    var busy by remember {mutableStateOf(false)}
    var checking by remember {mutableStateOf(false)}
    var checkResult by remember {mutableStateOf("")}
    var notice by remember {mutableStateOf("")}
    var sizes by remember {mutableStateOf(0L to 0L)}
    var choice by pref(settings,"pythonEngine","自动")
    var paths by remember {mutableStateOf(emptyList<String>())}
    var showFiles by rememberSaveable {mutableStateOf(false)}
    var selected by rememberSaveable {mutableStateOf("")}
    var envText by remember {mutableStateOf("")}
    var editEnv by rememberSaveable {mutableStateOf(false)}
    var draftEnv by rememberSaveable {mutableStateOf("")}
    var cleanup by remember {mutableStateOf<Boolean?>(null)}
    suspend fun refresh(){
        val data=engine.storage { store->
            Triple(store.projectBytes() to store.usedBytes(),store.environmentText(),runCatching {
                val saved=store.read()
                (0 until saved.length()).mapNotNull {saved.getJSONObject(it).takeIf {entry->entry.has("b")}?.getString("p")}
            })
        }
        sizes=data.first
        envText=data.second
        paths=data.third.getOrThrow()
    }
    fun task(selfTest:Boolean=false,action:suspend ()->String){
        if(busy)return
        busy=true
        checking=selfTest
        scope.launch {
            try {val result=action();if(selfTest)checkResult=result else notice=result;refresh()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){val message=e.localizedMessage ?: uiString(R.string.pref_action_failed);if(selfTest)checkResult=message else notice=message}
            finally {busy=false;checking=false}
        }
    }
    LaunchedEffect(engine){try {refresh()}catch(e:Exception){if(e is CancellationException)throw e;notice=e.localizedMessage.orEmpty()}}
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)task {
            val limit=(quota.toIntOrNull() ?: 128).coerceIn(1,256)*1024
            val (name,content)=withContext(Dispatchers.IO){
                val resolver=ctx.contentResolver
                val name=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {cursor->
                    if(cursor.moveToFirst())cursor.getString(0) else null
                } ?: error(uiString(R.string.pref_missing_file_name))
                require('/' !in name && '\\' !in name && name !in setOf("lib",".","..")){uiString(R.string.pref_choose_a_regular_file)}
                val bytes=ByteArrayOutputStream()
                requireNotNull(resolver.openInputStream(uri)).use {input->
                    val buffer=ByteArray(8192)
                    while(true){
                        val n=input.read(buffer)
                        if(n<0)break
                        require(bytes.size()+n<=limit){uiString(R.string.pref_file_exceeds_the_project_quota)}
                        bytes.write(buffer,0,n)
                    }
                }
                name to bytes.toByteArray().toHexString()
            }
            engine.storage {store->
                val files=store.read()
                check((0 until files.length()).none {files.getJSONObject(it).getString("p")==name}){uiString(R.string.pref_a_virtual_file_with_this_name)}
                files.put(JSONObject().put("p",name).put("b",content))
                store.write(files,limit)
                uiString(R.string.pref_imported_work, name)
            }
        }
    }
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null)task {
            val bytes=engine.storage {store->
                val files=store.read()
                (0 until files.length()).map {files.getJSONObject(it)}.first {it.getString("p")==selected}.getString("b").hexToByteArray()
            }
            withContext(Dispatchers.IO){requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use {it.write(bytes)}}
            uiString(R.string.pref_exported, selected.orEmpty())
        }
    }
    SettingsSection(uiString(R.string.pref_interpreter)){
        PythonPermission(settings)
        SettingsChoice(uiString(R.string.pref_engine),listOf("自动","CPython","MicroPython"),choice,
            uiString(R.string.pref_prefer_installed_cpython_otherwise_use_built),optionLabel=::prefLabel){choice=it;checkResult=""}
        SettingsLink("code",prefLabel(pythonExtensionsPage),uiString(R.string.pref_install_cpython_libraries_project_tools),open=extensions)
        SettingsInfo(uiString(R.string.pref_isolation),uiString(R.string.pref_use_relative_paths_for_project_files))
        SettingsAction(uiString(R.string.pref_test_isolation),if(checking)uiString(R.string.pref_starting_isolated_process) else checkResult.ifEmpty {uiString(R.string.pref_check_interpreter_virtual_directory_and_calculations)},!busy){task(true) {
            RuntimeRegistry.manual(ctx,project,pythonTool,uiString(R.string.pref_python_self_test)) {
                engine.run(pythonCheck,diagnostic=true)
            }
        }}
        SettingsInfo(uiString(R.string.pref_local_assistant_usage),"/python print(sum(range(10)))")
    }
    SettingsSection(uiString(R.string.pref_execution_limits)){
        SettingsChoice(uiString(R.string.pref_timeout_seconds),listOf("3","10","30"),timeout){timeout=it}
        if(choice!="CPython")SettingsChoice(uiString(R.string.pref_micropython_heap_mib),listOf("1","2","4"),heap){heap=it}
        SettingsChoice(uiString(R.string.pref_persistent_file_quota_kib),listOf("64","128","256"),quota){quota=it}
    }
    SettingsSection(uiString(R.string.pref_sandbox_storage)){
        SettingsAction(uiString(R.string.pref_project_environment_variables),uiString(R.string.pref_read_with_os_environ_or_os),!busy){draftEnv=envText;editEnv=true}
        SettingsSwitch(uiString(R.string.pref_keep_virtual_files_between_runs),persist=="开",summary=uiString(R.string.pref_keep_private_work_only_without_a)){persist=if(it)"开" else "关"}
        SettingsAction(uiString(R.string.pref_import_into_work),uiString(R.string.pref_copy_a_file_from_the_system),!busy && persist=="开"){importer.launch(arrayOf("*/*"))}
        SettingsAction(uiString(R.string.pref_export_virtual_file),uiString(R.string.pref_files_saved, paths.size),!busy && paths.isNotEmpty()){showFiles=true}
        SettingsInfo(uiString(R.string.pref_virtual_storage),uiString(R.string.pref_project_b_all_projects_b_4, sizes.first, sizes.second))
        SettingsAction(uiString(R.string.pref_clear_this_project),enabled=!busy && sizes.first>0){cleanup=false}
        SettingsAction(uiString(R.string.pref_clear_all_python_environments),enabled=!busy && sizes.second>0){cleanup=true}
    }
    if((busy && !checking) || notice.isNotEmpty())SettingsSection(uiString(R.string.pref_execution_result)){SettingsInfo(if(busy)uiString(R.string.pref_working_549) else uiString(R.string.pref_result_550),notice)}
    val envError=remember(draftEnv){runCatching {PythonFiles.parseEnvironment(draftEnv)}.exceptionOrNull()?.message}
    DialogWhen(editEnv){WorkspaceDialog(onDismissRequest={editEnv=false},title=uiString(R.string.pref_project_environment_variables),text={
        Column {
            AideInput(draftEnv,{draftEnv=it.take(4096)},label=uiString(R.string.pref_one_name_value_per_line),hint="MODE=debug",maxLines=8)
            if(envError!=null)Text(envError)
        }
    },confirmButton={WorkbenchButton({val text=draftEnv;editEnv=false;task {engine.storage {it.setEnvironment(text)};uiString(R.string.pref_environment_saved)}},enabled=envError==null){Text(uiString(R.string.pref_save))}},
        dismissButton={WorkbenchButton({editEnv=false}){Text(uiString(R.string.pref_cancel))}})}
    DialogWhen(showFiles){WorkspaceDialog(onDismissRequest={showFiles=false},title=uiString(R.string.pref_choose_a_file_to_export),text={
        LazyColumn(Modifier.heightIn(max=360.dp)){items(paths,key={it}){path->
            SettingsAction(path){selected=path;showFiles=false;exporter.launch(path.substringAfterLast('/'))}
        }}
    },confirmButton={WorkbenchButton({showFiles=false}){Text(uiString(R.string.pref_close))}})}
    DialogRequest(cleanup){all->WorkspaceDialog(onDismissRequest={cleanup=null},title=if(all)uiString(R.string.pref_clear_all_python_environments_555) else uiString(R.string.pref_clear_python_data_for_this_project),
        text={Text(uiString(R.string.pref_delete_virtual_files_project_modules_custom))},
        confirmButton={WorkbenchButton({cleanup=null;task {engine.storage {it.clear(all)};uiString(R.string.pref_virtual_files_cleared)}}){Text(uiString(R.string.pref_clear))}},
        dismissButton={WorkbenchButton({cleanup=null}){Text(uiString(R.string.pref_cancel))}})}
}
