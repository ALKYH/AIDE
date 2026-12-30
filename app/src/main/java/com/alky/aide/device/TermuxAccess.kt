package com.alky.aide

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun TermuxAccess(context:Context){
    val runtime=TermuxRuntime
    val pack=remember(context){runtime.pack(context)}
    if(pack==null || !runtime.supported(context)){
        SettingsInfo(uiString(R.string.pref_built_in_bash_unavailable),uiString(R.string.pref_arm64_and_x86_64_only_use))
        return
    }
    val progress by runtime.status.collectAsState()
    val execution by runtime.execution.collectAsState()
    val action=progress
    val installed=remember(action?.busy,action?.label){runtime.installed(context)}
    val scope=rememberCoroutineScope()
    var error by remember {mutableStateOf("")}
    fun manage(operation:RuntimeOperation,uri:Uri?=null){
        scope.launch {
            error=""
            try {RuntimeRegistry.manage(context,RuntimeKind.BASH,operation,uri)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.localizedMessage ?: uiString(R.string.pref_runtime_operation_failed)}
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)manage(RuntimeOperation.Import,uri)
    }
    var confirm by remember {mutableStateOf(false)}
    val bytes=pack.archive.size
    val title="Termux Bash "+pack.version
    val detail=when {
        execution!=null -> execution.orEmpty()
        action?.busy==true ->action.label
        installed -> uiString(R.string.pref_ready_bash_and_android_commands)
        action!=null -> action.label
        else -> uiString(R.string.pref_terminal_download_notice, (bytes+1048575)/1048576)
    }
    Column(Modifier.fillMaxWidth()){
        SettingsInfo(title,error.ifEmpty {detail})
        if(action?.busy==true){
            SettingsForm {
                if(action.total>0)LinearProgressIndicator(progress=(action.received.toFloat()/action.total).coerceIn(0f,1f),modifier=Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                WorkbenchButton({runtime.cancel()}){Text(uiString(R.string.pref_cancel_setup))}
            }
        }else if(installed)SettingsAction(uiString(R.string.pref_remove_runtime),uiString(R.string.pref_keep_the_terminal_home_directory_and),enabled=execution==null){confirm=true}
        else {
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                WorkbenchButton({manage(RuntimeOperation.Install)},emphasis=WorkbenchEmphasis.Primary){Text(uiString(R.string.pref_download_and_install))}
                WorkbenchButton({
                    runCatching {picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}
                        .onFailure {error=uiString(R.string.pref_cannot_open_the_system_file_picker)}
                }){Text(uiString(R.string.pref_import_zip))}
            }
            SettingsInfo(uiString(R.string.pref_offline_package),pack.archive.name)
        }
    }
    if(confirm)WorkspaceDialog({confirm=false},uiString(R.string.pref_remove_bash_runtime),text={
        Text(uiString(R.string.pref_the_built_in_terminal_will_need))
    },confirmButton={WorkbenchButton({confirm=false;manage(RuntimeOperation.Remove)}){Text(uiString(R.string.pref_remove))}},
        dismissButton={WorkbenchButton({confirm=false}){Text(uiString(R.string.pref_cancel))}})
}

@Composable internal fun TermuxInstallation(context:Context){
    SettingsSection(uiString(R.string.pref_built_in_terminal)){
        TermuxAccess(context)
        SettingsInfo(uiString(R.string.pref_scope),uiString(R.string.pref_commands_run_in_the_project_with))
        SettingsLink("book",uiString(R.string.pref_runtime_and_source),uiString(R.string.pref_official_termux_bootstrap_bash_gpl_3)){
            val tag=TermuxRuntime.pack(context)?.tag.orEmpty()
            val url="https://github.com/termux/termux-packages/releases/tag/"+Uri.encode(tag)
            runCatching {context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
        }
    }
}
