package com.alky.aide

import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun openTermuxConfiguration(context:Context) {
    val intent=context.packageManager.getLaunchIntentForPackage("com.termux") ?: error(uiString(R.string.pref_install_and_open_termux_first))
    val command="""mkdir -p ~/.termux && (grep -qx 'allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null || printf '\nallow-external-apps=true\n' >> ~/.termux/termux.properties) && termux-reload-settings"""
    context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(uiString(R.string.pref_termux_setup),command))
    context.startActivity(intent)
}

@Composable
internal fun InstallTermuxAction(context:ComponentActivity,largePages:Boolean,feedback:(String)->Unit){
    var preparing by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun install(){
        preparing=true
        scope.launch {
            try {
                val uri=withContext(Dispatchers.IO){ToolDownloads.installer(context)}
                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }catch(e:Exception){feedback(e.localizedMessage.orEmpty())}finally{preparing=false}
        }
    }
    val sources=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()){
        if(context.packageManager.canRequestPackageInstalls())install() else feedback(uiString(R.string.pref_allow_aide_to_install_apps_now))
    }
    WorkbenchButton({
        try {
            if(largePages)context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/apps/details?id=com.termux")))
            else if(context.packageManager.canRequestPackageInstalls())install()
            else sources.launch(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+context.packageName)))
        }catch(e:Exception){feedback(e.localizedMessage.orEmpty())}
    },enabled=!preparing,emphasis=WorkbenchEmphasis.Primary){Text(if(largePages)uiString(R.string.pref_get_compatible_termux) else if(preparing)uiString(R.string.pref_preparing_package) else uiString(R.string.pref_download_and_install_full_termux))}
}

@Composable
fun TermuxWizard(ws:Workspace,sdk:String,actionLabel:String=uiString(R.string.pref_install_sdk_and_build_tools),requireGrant:Boolean=false,setup:()->Unit) {
    val context=requireNotNull(androidx.activity.compose.LocalActivity.current) as ComponentActivity
    fun installed()=try {context.packageManager.getPackageInfo("com.termux",0).versionName} catch(_:PackageManager.NameNotFoundException){null}
    val largePages=remember { android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)>4096 }
    fun compatibleEdition() {
        context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/apps/details?id=com.termux")))
    }
    var version by remember {mutableStateOf(installed())}
    var feedback by remember {mutableStateOf("")}
    var resume by remember {mutableIntStateOf(0)}
    DisposableEffect(context) {
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_RESUME){version=installed();resume++} }
        context.lifecycle.addObserver(observer)
        onDispose {context.lifecycle.removeObserver(observer)}
    }
    val guide=remember(context){context.getSharedPreferences("first-run",Context.MODE_PRIVATE)}
    val state by pref(guide,"envState","")
    val info by pref(guide,"envInfo","")
    val details by pref(guide,"envDetails","")
    val checkedSdk by pref(guide,"envSdk","")
    val job by pref(guide,"envJob","")
    val scope=rememberCoroutineScope()
    val allowed=context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED
    fun probe(){scope.launch(Dispatchers.IO){ws.guideCommand(false,sdk)}}
    val grant=androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()){ok->
        if(ok){resume++}else feedback=uiString(R.string.pref_grant_termux_command_access_in_system)
    }
    LaunchedEffect(ws,sdk,resume,allowed){if(version!=null && allowed)probe()}
    LaunchedEffect(job,state){
        if(job.isNotBlank())expireGuideRequest(guide,job,state)
        else if(version!=null && allowed && (state=="verify" || checkedSdk.isNotBlank() && checkedSdk!=sdk))probe()
    }
    val waiting=state in setOf("checking","installing")
    val summary=when {
        version==null->uiString(R.string.pref_full_termux_not_installed)
        !allowed->uiString(R.string.pref_termux_command_access_required)
        checkedSdk!=sdk || state=="checking"->uiString(R.string.pref_checking_sdk, sdk)
        state=="ready"->uiString(R.string.pref_build_tools_ready)
        state=="missing"->uiString(R.string.pref_setup_needed, info)
        state=="blocked"->info.ifBlank {uiString(R.string.pref_no_environment_data_from_termux)}
        state=="installing"->uiString(R.string.pref_setting_up_tools)
        else->uiString(R.string.pref_waiting_to_check)
    }
    val current=details.takeIf {allowed && checkedSdk==sdk}.orEmpty()
    TermuxInstallation(context)
    SettingsSection(uiString(R.string.pref_full_termux_build_tools_and_packages)){
        SettingsInfo("Termux",version?.let {uiString(R.string.pref_installed_1165, it)} ?: if(largePages)uiString(R.string.pref_install_the_google_play_version_with) else uiString(R.string.pref_get_the_stable_version_from_f))
        if(version==null)SettingsForm {InstallTermuxAction(context,largePages){feedback=it}}
        else if(largePages && version?.startsWith("0.1")==true)
            SettingsLink("device",uiString(R.string.pref_view_compatible_versions),uiString(R.string.pref_if_bootstrap_fails_try_the_google)){compatibleEdition()}
        SettingsLink("book",uiString(R.string.pref_source_and_license),"F-Droid"){context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://f-droid.org/packages/com.termux/")))}
    }
    if(version!=null)SettingsSection(uiString(R.string.pref_build_tools)){
        SettingsInfo(uiString(R.string.pref_status_1172),summary)
        EnvironmentDetails(current)
        SettingsAction(if(allowed)uiString(R.string.pref_check_again) else uiString(R.string.pref_grant_access_and_check),enabled=!waiting){if(allowed)probe() else grant.launch(termuxPermission)}
        if(!allowed || state=="blocked")SettingsAction(uiString(R.string.pref_copy_setup_and_open_termux),uiString(R.string.pref_paste_in_termux_and_press_enter)){
            runCatching {openTermuxConfiguration(context)}.onFailure {feedback=it.localizedMessage.orEmpty()}
        }
        SettingsAction(actionLabel,enabled=!waiting && (!requireGrant || allowed),click=setup)
    }
    if(feedback.isNotBlank())SettingsCard {SettingsInfo(uiString(R.string.pref_result),feedback)}
}

@Composable internal fun EnvironmentDetails(details:String){
    details.lineSequence().filter(String::isNotBlank).forEach {line->
        val label=line.substringBefore(" · ")
        val value=line.substringAfter(" · ","").trim()
        if(label==line)SettingsInfo(uiString(R.string.pref_check_details),line) else SettingsInfo(label,value.ifBlank {uiString(R.string.pref_no_version_reported)})
    }
}
