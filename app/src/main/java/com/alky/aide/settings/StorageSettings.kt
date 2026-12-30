package com.alky.aide

import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*


@Composable private fun storageAccess(ready:()->Unit,notice:(String)->Unit):()->Unit {
    val ctx=LocalContext.current
    val settings=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(Build.VERSION.SDK_INT>=30 && Environment.isExternalStorageManager())ready() else notice(uiString(R.string.pref_no_access_private_and_default_external))
    }
    val legacy=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        if(it)ready() else notice(uiString(R.string.pref_shared_folder_access_required))
    }
    return {
        try {
            if(Build.VERSION.SDK_INT>=30){
                if(Environment.isExternalStorageManager())ready()
                else settings.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+ctx.packageName)))
            } else if(ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED)ready()
            else legacy.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }catch(e:Exception){notice(e.localizedMessage.orEmpty())}
    }
}

@Composable internal fun StorageSettings(ws:Workspace,canMove:Boolean, newProjectsOnly:Boolean = false){
    val ctx=LocalContext.current
    val prefs=WorkspaceStorage.prefs(ctx)
    val mode by pref(prefs,"default",WorkspaceStorage.external)
    var notice by rememberSaveable {mutableStateOf("")}
    var custom by rememberSaveable {mutableStateOf("")}
    var confirm by rememberSaveable {mutableStateOf(false)}
    var copying by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun choose(location:String){
        runCatching {
            WorkspaceStorage.verifyBase(ctx,location)
            prefs.edit().putString("default",location).apply()
        }.onSuccess {notice=uiString(R.string.pref_new_and_imported_projects_use_this)}.onFailure {notice=it.localizedMessage.orEmpty()}
    }
    val grant=storageAccess({if(custom.isNotEmpty())choose(custom)},{notice=it})
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null)runCatching {
            val path=WorkspaceStorage.selectedFolder(ctx,uri)
            ctx.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            custom=path.path
            if(runCatching { WorkspaceStorage.verifyBase(ctx,custom) }.isSuccess)choose(custom)
            else notice=uiString(R.string.pref_git_needs_direct_access_grant_file)
        }.onFailure {notice=it.localizedMessage.orEmpty()}
    }
    if (!newProjectsOnly) DirectoryAccessSettings(ctx.getSharedPreferences("studio",0))
    val content: @Composable ColumnScope.() -> Unit = {
        val outside=WorkspaceStorage.title(WorkspaceStorage.external)
        val inside=WorkspaceStorage.title(WorkspaceStorage.internal)
        val detail=when(mode){
            WorkspaceStorage.external->uiString(R.string.pref_app_specific_storage_no_permission_required)
            WorkspaceStorage.internal->uiString(R.string.pref_aide_only)
            else->uiString(R.string.pref_device_or_sd_card)
        }
        SettingsChoice(if(newProjectsOnly)uiString(R.string.pref_new_projects) else uiString(R.string.pref_default_location),listOf(outside,inside,"自选目录"),WorkspaceStorage.title(mode),summary=detail,optionLabel=::prefLabel){label->
            when(label){
                outside->{custom="";choose(WorkspaceStorage.external)}
                inside->{custom="";choose(WorkspaceStorage.internal)}
                else->picker.launch(null)
            }
        }
        val path=runCatching {WorkspaceStorage.base(ctx,mode).path}.getOrDefault(mode)
        if(mode.startsWith("/"))SettingsLink("files",uiString(R.string.pref_choose_another_folder),path){picker.launch(null)}
        else if (!newProjectsOnly) SettingsInfo(uiString(R.string.pref_storage_path),path)
        if((newProjectsOnly || ws.isDeviceProject) && notice.isNotBlank())SettingsInfo(uiString(R.string.pref_save_status),notice)
        if(custom.isNotEmpty() && custom!=mode)SettingsAction(uiString(R.string.pref_grant_access_and_use_this_folder),custom){grant()}
    }
    if (newProjectsOnly) {
        SettingsCard(content=content)
        return
    }
    SettingsSection(uiString(R.string.pref_new_project),content)
    if(!ws.isDeviceProject)SettingsSection(uiString(R.string.pref_current_workspace)){
        SettingsInfo(uiString(R.string.pref_project_path),ws.root.path)
        if(prefs.getString("mode."+ws.projectId,null)!=mode){
            SettingsAction(if(copying)uiString(R.string.pref_copying) else uiString(R.string.pref_move_this_project_to_the_default),if(canMove)null else uiString(R.string.pref_wait_for_project_tasks_to_finish),
                enabled=canMove && !copying){confirm=true}
        }
        if(notice.isNotBlank())SettingsInfo(uiString(R.string.pref_migration),notice)
    }
    DialogRequest(if(copying)true else if(confirm)false else null){inProgress->
        WorkspaceDialog(onDismissRequest={if(!inProgress)confirm=false},title=if(inProgress)uiString(R.string.pref_copying_workspace) else uiString(R.string.pref_switch_project_directory),
            text={PanelSwap(inProgress){working->
                if(working)LinearProgressIndicator(Modifier.fillMaxWidth())
                else Text(uiString(R.string.pref_copy_source_and_repository_then_reopen))
            }},confirmButton={if(!inProgress)WorkbenchButton({
                confirm=false;copying=true
                scope.launch {
                    try{withContext(Dispatchers.IO){WorkspaceStorage.relocate(ws,mode)}}
                    catch(e:Exception){notice=e.localizedMessage.orEmpty()}finally{copying=false}
                }
            }){Text(uiString(R.string.pref_copy_and_switch))}},dismissButton={if(!inProgress)WorkbenchButton({confirm=false}){Text(uiString(R.string.pref_cancel))}})
    }
}

@Composable internal fun StorageRecovery(message:String,custom:Boolean,retry:()->Unit,projects:()->Unit){
    var notice by remember {mutableStateOf(message)}
    val grant=storageAccess(retry,{notice=it})
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),verticalArrangement=Arrangement.Center){
        Text(uiString(R.string.pref_workspace_unavailable),style=MaterialTheme.typography.headlineSmall)
        Text(notice,Modifier.padding(vertical=12.dp))
        WorkbenchButton(retry,emphasis=WorkbenchEmphasis.Primary){Text(uiString(R.string.pref_reopen))}
        if(custom)WorkbenchButton(grant){Text(uiString(R.string.pref_restore_directory_access))}
        WorkbenchButton(projects){Text(uiString(R.string.pref_choose_another_project))}
    }
}
