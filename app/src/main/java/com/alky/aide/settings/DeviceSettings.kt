package com.alky.aide

import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku
import java.io.File

// Migrate the old browser choice once. Further installation/debugging changes
// must not change the access mode of the file browser, or vice versa.
@Composable private fun directoryPreference(settings:SharedPreferences):MutableState<String>{
    val initial=remember(settings){DeviceMode.from(settings.getString("deviceMode",null)).name}
    val selected=pref(settings,directoryModeKey,initial)
    SideEffect {
        if(!settings.contains(directoryModeKey))settings.edit().putString(directoryModeKey,initial).apply()
    }
    return selected
}

@Composable internal fun rememberDirectoryMode():DeviceMode {
    val settings=LocalContext.current.getSharedPreferences("studio",0)
    return DeviceMode.from(directoryPreference(settings).value)
}

@Composable internal fun DirectoryAccessSettings(settings:SharedPreferences){
    var selected by directoryPreference(settings)
    val mode=DeviceMode.from(selected)
    var browsing by remember(mode){mutableStateOf(false)}
    SettingsSection(uiString(R.string.pref_elevated_directory_access)){
        SettingsChoice(uiString(R.string.pref_access_method),DeviceMode.entries.map {it.title},mode.title,
            summary=uiString(R.string.pref_only_for_manual_browsing_assistant_and),optionLabel=::prefLabel){title->
            selected=DeviceMode.entries.first {it.title==title}.name
        }
        PanelSwap(mode){shown->Column {
            if(shown==DeviceMode.STANDARD)SettingsInfo(uiString(R.string.pref_standard_access),uiString(R.string.pref_use_the_system_picker_or_authorized))
            else{
                DeviceAuthorization(shown,directory=true)
                SettingsLink("files",uiString(R.string.pref_browse_root),if(shown==DeviceMode.SHIZUKU)
                    uiString(R.string.pref_read_only_directories_visible_to_adb) else uiString(R.string.pref_read_only_list_directories_with_root)){browsing=true}
            }
        }}
    }
    if(browsing && mode!=DeviceMode.STANDARD)RootBrowser(mode){browsing=false}
}

@Composable internal fun DeviceSettings(settings:SharedPreferences) {
    directoryPreference(settings)
    var selected by pref(settings,"deviceMode",DeviceMode.STANDARD.name)
    val mode=DeviceMode.from(selected)
    var quick by pref(settings,"quickInstall","开")
    var launch by pref(settings,"launchInstalled","开")
    var logs by pref(settings,"deviceLogs","开")
    SettingsSection(uiString(R.string.pref_installation_method)){
        SettingsChoice(uiString(R.string.pref_launch_method),DeviceMode.entries.map {it.title},mode.title,optionLabel=::prefLabel){title->
            selected=DeviceMode.entries.first {it.title==title}.name
        }
        PanelSwap(mode){shown->Column {
            if(shown==DeviceMode.STANDARD)SettingsInfo(uiString(R.string.pref_installation_confirmation),uiString(R.string.pref_show_the_android_installation_prompt))
            else DeviceAuthorization(shown,directory=false)
        }}
    }
    PanelExpansion(mode!=DeviceMode.STANDARD){
        SettingsSection(uiString(R.string.pref_project_debugging)){
            ToggleRow(uiString(R.string.pref_quick_install_project_apk),quick=="开"){quick=if(it)"开" else "关"}
            if(quick=="开")ToggleRow(uiString(R.string.pref_launch_after_installation),launch=="开"){launch=if(it)"开" else "关"}
            ToggleRow(uiString(R.string.pref_project_logs),logs=="开"){logs=if(it)"开" else "关"}
        }
    }
}

@Composable private fun DeviceAuthorization(mode:DeviceMode,directory:Boolean){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val requestCode=if(directory)4202 else 4201
    var feedback by remember(mode){mutableStateOf("")}
    var probing by remember(mode){mutableStateOf(false)}
    var status by remember {mutableStateOf("")}
    var linked by remember {mutableStateOf(false)}
    var authorized by remember {mutableStateOf(false)}
    DisposableEffect(lifecycle,mode,requestCode) {
        fun refresh(){
            linked=runCatching {Shizuku.pingBinder()}.getOrDefault(false)
            authorized=runCatching {DeviceAccess.brokerReady()}.getOrDefault(false)
            status=DeviceAccess.brokerStatus()
        }
        val received=Shizuku.OnBinderReceivedListener {refresh();feedback=""}
        val dead=Shizuku.OnBinderDeadListener {
            refresh()
            feedback=uiString(R.string.pref_disconnected_restart_shizuku_then_reopen_aide)
        }
        val permission=Shizuku.OnRequestPermissionResultListener {code,grant->
            if(code==requestCode){refresh();feedback=if(grant==0)"" else uiString(R.string.pref_access_denied_allow_aide_in_shizuku)}
        }
        val observer=LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_RESUME)refresh()}
        lifecycle.addObserver(observer)
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
        refresh()
        onDispose {
            lifecycle.removeObserver(observer)
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeRequestPermissionResultListener(permission)
        }
    }
    if(mode==DeviceMode.SHIZUKU || linked){
        SettingsInfo(uiString(R.string.pref_shizuku_status),if(!linked && directory)uiString(R.string.pref_start_shizuku_then_reopen_aide_if) else status)
        if(!authorized)SettingsAction(uiString(R.string.pref_request_shizuku_access)){
            runCatching {
                check(Shizuku.pingBinder() && !Shizuku.isPreV11()){uiString(R.string.pref_start_shizuku_first)}
                if(Shizuku.shouldShowRequestPermissionRationale())error(uiString(R.string.pref_allow_aide_in_shizuku))
                Shizuku.requestPermission(requestCode)
            }.onFailure {feedback=it.localizedMessage.orEmpty()}
        }
    }
    if(mode==DeviceMode.SHIZUKU){
        if(directory && authorized && DeviceAccess.rootBroker())
            SettingsInfo(uiString(R.string.pref_root_service_active),uiString(R.string.pref_select_root_or_switch_shizuku_to))
        SettingsLink("device",uiString(R.string.pref_open_shizuku)){runCatching {
            val manager=context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
            context.startActivity(manager ?: Intent(Intent.ACTION_VIEW,Uri.parse("https://shizuku.rikka.app/download/")))
        }.onFailure {feedback=it.localizedMessage.orEmpty()}}
    }else{
        SettingsAction(if(probing)uiString(R.string.pref_checking) else uiString(R.string.pref_request_root_access),
            uiString(R.string.pref_verify_uid_0_with_root_shizuku),enabled=!probing){
            probing=true
            feedback=""
            scope.launch {
                try {feedback=DeviceAccess.verifyRoot(context)}
                catch(e:CancellationException){throw e}
                catch(e:java.io.IOException){feedback=uiString(R.string.pref_no_usable_su_check_your_root)}
                catch(e:Exception){feedback=uiString(R.string.pref_root_unavailable)+e.localizedMessage}
                finally {probing=false}
            }
        }
    }
    if(feedback.isNotEmpty())SettingsInfo(uiString(R.string.pref_access_result),feedback)
}

@Composable internal fun ProjectLogButton(ws:Workspace,file:File,mode:DeviceMode){
    var open by remember(file,mode){mutableStateOf(false)}
    var refresh by remember {mutableIntStateOf(0)}
    WorkbenchButton({open=true}){Text(uiString(R.string.pref_view_project_logs))}
    DialogWhen(open){
        var output by remember {mutableStateOf("")}
        var loading by remember {mutableStateOf(true)}
        LaunchedEffect(file,mode,refresh){
            loading=true
            try {output=DeviceAccess.logs(ws,file,mode)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){output=uiString(R.string.pref_read_failed)+e.localizedMessage}
            finally {loading=false}
        }
        WorkspaceDialog(onDismissRequest={open=false},title=uiString(R.string.pref_project_logs),text={
            if(loading)LinearProgressIndicator(Modifier.fillMaxWidth()) else SelectionContainer{
                Text(output,Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={WorkbenchButton({open=false}){Text(uiString(R.string.pref_close))}},dismissButton={WorkbenchButton({refresh++},enabled=!loading){Text(uiString(R.string.pref_refresh))}})
    }
}
