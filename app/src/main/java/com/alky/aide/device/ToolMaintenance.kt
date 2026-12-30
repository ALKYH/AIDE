package com.alky.aide

import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.*

private fun mib(bytes:Long)="%.1f MiB".format(Locale.ROOT,bytes/1048576.0)

@Composable internal fun ToolMaintenance(openEnvironment:()->Unit){
    val context=LocalContext.current
    val prefs=remember(context){ToolDownloads.prefs(context)}
    val activity by ToolDownloads.activity.collectAsState()
    val scope=rememberCoroutineScope()
    var confirm by remember {mutableStateOf<OptionalTool?>(null)}
    var feedback by remember {mutableStateOf("")}
    val largePages=remember {android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)>4096}
    SettingsSection(uiString(R.string.pref_optional_components)){
        SettingsAction(uiString(R.string.pref_check_for_updates),enabled=OptionalTool.entries.any {activity[it]?.busy!=true}){
            OptionalTool.entries.filter {activity[it]?.busy!=true}.forEach {ToolDownloads.check(context,it)}
        }
    }
    OptionalTool.entries.forEach {tool->key(tool){
        val active by pref(prefs,"active."+tool.name,"")
        val offer by pref(prefs,"offer."+tool.name,"")
        val current=remember(active,activity[tool]){ToolDownloads.local(context,tool)}
        val available=remember(offer){ToolDownloads.available(context,tool)}
        val bytes=remember(offer){ToolDownloads.downloadSize(context,tool)}
        val update=current!=null && compareToolVersions(available,current.version)>0
        val job=activity[tool]
        val title=when(tool){OptionalTool.TERMUX->uiString(R.string.pref_termux_terminal);OptionalTool.JADX->uiString(R.string.pref_jadx_read_source);OptionalTool.APKTOOL->uiString(R.string.pref_apktool_edit_and_rebuild)}
        val icon=when(tool){OptionalTool.TERMUX->"term";OptionalTool.JADX->"code";OptionalTool.APKTOOL->"release"}
        val installed=if(tool==OptionalTool.TERMUX)runCatching {context.packageManager.getPackageInfo("com.termux",0).versionName}.getOrNull() else null
        WorkflowCard(icon,title,job?.label ?: installed?.let {uiString(R.string.pref_installed_1220)+it} ?: current?.let {uiString(R.string.pref_downloaded)+it.version} ?: uiString(R.string.pref_not_downloaded)+available){
                SettingsInfo(uiString(R.string.pref_purpose),prefLabel(tool.purpose),"info")
                SettingsInfo(uiString(R.string.pref_available_version),available,"release")
                if(bytes>0)SettingsInfo(uiString(R.string.pref_download_size),mib(bytes),"files")
                if(installed!=null)SettingsInfo(uiString(R.string.pref_installed_version),installed,"term")
                SettingsInfo(uiString(R.string.pref_local_copy),current?.let {"${it.version} · ${mib(it.bytes)}"} ?: uiString(R.string.pref_not_downloaded_1228))
                if(update && bytes>0)SettingsInfo(uiString(R.string.pref_update_size),mib(bytes))
                if(job!=null){
                    if(job.busy && job.total>0)LinearProgressIndicator(progress=(job.received.toFloat()/job.total).coerceIn(0f,1f),modifier=Modifier.fillMaxWidth())
                    else if(job.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                    SettingsInfo(uiString(R.string.pref_download_status),job.label+if(job.busy && job.received>0)" · "+mib(job.received) else "")
                }
                FlowRow(Modifier.padding(horizontal=16.dp,vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    WorkbenchButton({ToolDownloads.fetch(context,tool)},enabled=job?.busy!=true,emphasis=WorkbenchEmphasis.Secondary){
                        Text(if(current==null)uiString(R.string.pref_download) else if(update)uiString(R.string.pref_update_to, available) else uiString(R.string.pref_download_again))
                    }
                    if(current!=null)WorkbenchButton({confirm=tool},enabled=job?.busy!=true){Text(uiString(R.string.pref_clear))}
                    if(tool==OptionalTool.TERMUX && current!=null) WorkbenchButton({
                        scope.launch {
                            try{
                                if(largePages)context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/apps/details?id=com.termux")))
                                else {
                                    val uri=withContext(Dispatchers.IO){ToolDownloads.installer(context)}
                                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                }
                            }catch(e:Exception){feedback=e.localizedMessage.orEmpty()}
                        }
                    },enabled=job?.busy!=true){Text(if(largePages)uiString(R.string.pref_compatible_build) else uiString(R.string.pref_install))}
                }
        }
        if(tool==OptionalTool.TERMUX)WorkflowCard("settings",uiString(R.string.pref_set_up_build_tools_1235),uiString(R.string.pref_jdk_android_sdk_and_gradle)){
            val guide=remember(context){context.getSharedPreferences("first-run",0)}
            val details by pref(guide,"envDetails","")
            if(details.isBlank())SettingsInfo(uiString(R.string.pref_status_1172),uiString(R.string.pref_no_results_yet))
            else EnvironmentDetails(details)
            SettingsLink("term",uiString(R.string.pref_open_setup),open=openEnvironment)
        }
    }}
    if(feedback.isNotEmpty())SettingsCard {SettingsInfo(uiString(R.string.pref_result),feedback)}
    DialogRequest(confirm){tool->WorkspaceDialog(onDismissRequest={confirm=null},title=uiString(R.string.pref_cleanup_confirm, prefLabel(tool.title)),
        text={Text(uiString(R.string.pref_removes_downloaded_files_aide_downloads_them))},
        confirmButton={WorkbenchButton({confirm=null;ToolDownloads.clear(context,tool)}){Text(uiString(R.string.pref_clear_downloads))}},
        dismissButton={WorkbenchButton({confirm=null}){Text(uiString(R.string.pref_cancel))}})}
}
