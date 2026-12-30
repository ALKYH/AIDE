package com.alky.aide

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.util.UUID

private val termuxStorage = linkedMapOf(
    "sdk" to R.string.pref_android_sdk_tools_and_platforms,
    "managed" to R.string.pref_aide_gradle_cache,
    "shared" to R.string.pref_shared_termux_gradle_cache
)
private fun storagePrefs(ctx:Context)=ctx.getSharedPreferences("environment-storage",Context.MODE_PRIVATE)

private fun Workspace.storageCommand(target:String){
    require(target=="scan" || target in termuxStorage)
    val store=storagePrefs(context)
    val id=UUID.randomUUID().toString()
    synchronized(store){
        val active=store.getString("request","").orEmpty()
        check(active.isEmpty() || System.currentTimeMillis()-store.getLong("started",0)>180000){uiString(R.string.pref_storage_operation_in_progress)}
        store.edit().putString("request",id).putString("target",target).putLong("started",System.currentTimeMillis())
            .putString("message",if(target=="scan")uiString(R.string.pref_checking_termux_storage) else uiString(R.string.pref_cleaning)).commit()
    }
    try {
        val script=context.assets.open("environment-storage.sh").bufferedReader().use {it.readText().replace("\r\n","\n")}
        dispatchTermux(id,"target="+target+"\n"+script,false,uiString(R.string.pref_development_storage),callbackHost="environment-storage")
    } catch(e:Exception){
        store.edit().remove("request").putString("message",e.localizedMessage ?: uiString(R.string.pref_could_not_start_termux)).apply()
    }
}

internal fun finishEnvironmentStorage(context:Context,id:String,result:Bundle?){
    val store=storagePrefs(context)
    synchronized(store){
        if(store.getString("request",null)!=id)return
        val target=store.getString("target","scan") ?: "scan"
        val edit=store.edit().remove("request")
        try{
            check(result!=null && result.getInt("exitCode",-1)==0 && result.getString("errmsg").isNullOrBlank()){
                listOfNotNull(result?.getString("errmsg"),result?.getString("stderr")).joinToString(" ").trim().takeLast(360)
                    .ifBlank {uiString(R.string.pref_termux_did_not_finish_scan_again)}
            }
            val counts=result.getString("stdout").orEmpty().lineSequence().associate {
                it.substringBefore(' ') to it.substringAfter(' ',"").trim().toLongOrNull()
            }
            val keys=if(target=="scan")termuxStorage.keys else setOf(target)
            for(key in keys){
                val bytes=requireNotNull(counts[key]){uiString(R.string.pref_incomplete_results_scan_again)}
                require(bytes>=0)
                edit.putString("bytes."+key,if(target=="scan")bytes.toString() else "0")
            }
            val msg=if(target=="scan")uiString(R.string.pref_termux_storage_updated) else
                uiString(R.string.pref_cleared)+uiString(termuxStorage.getValue(target))+" · "+Formatter.formatFileSize(context,counts.getValue(target)!!)
            edit.putString("message",msg)
            if(target=="sdk")context.getSharedPreferences("first-run",0).edit().putString("envState","verify").apply()
        }catch(e:Exception){
            termuxStorage.keys.forEach {edit.remove("bytes."+it)}
            edit.putString("message",e.localizedMessage ?: uiString(R.string.pref_scan_again))
        }
        edit.apply()
    }
}

@Composable internal fun EnvironmentStorageScreen(ws:Workspace){
    val ctx=ws.context
    val store=remember(ctx){storagePrefs(ctx)}
    val message by pref(store,"message",uiString(R.string.pref_scan_to_see_sdk_and_gradle))
    val request by pref(store,"request","")
    var timedOut by remember(request){mutableStateOf(false)}
    LaunchedEffect(request){
        if(request.isNotEmpty()){
            delay((store.getLong("started",0)+180001-System.currentTimeMillis()).coerceIn(0,180001))
            timedOut=true
        }
    }
    val waiting=request.isNotEmpty() && !timedOut
    var confirm by remember {mutableStateOf("")}
    var note by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    val jobs by ToolDownloads.activity.collectAsState()
    var revision by remember {mutableIntStateOf(0)}
    var localBusy by remember {mutableStateOf(false)}
    val local by produceState<Map<OptionalTool,Long>>(emptyMap(),revision,jobs.mapValues {it.value.busy}){
        value=withContext(Dispatchers.IO){OptionalTool.entries.associateWith {ToolDownloads.storedBytes(ctx,it)}}
    }
    fun launch(target:String){runCatching {ws.storageCommand(target)}.onFailure {note=it.localizedMessage.orEmpty()}}
    val permission="com.termux.permission.RUN_COMMAND"
    val grant=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        if(ok)launch("scan") else note=uiString(R.string.pref_install_termux_enable_external_commands_and)
    }
    SettingsSection(uiString(R.string.pref_downloaded_components)){
        OptionalTool.entries.forEach {tool->
            val bytes=local[tool]
            StorageRow(prefLabel(tool.title),bytes,ctx,enabled=!localBusy && jobs[tool]?.busy!=true){confirm=tool.name}
        }
        if(note.isNotEmpty())SettingsInfo(uiString(R.string.pref_result_1195),note)
    }
    val sizes=termuxStorage.keys.associateWith {key->pref(store,"bytes."+key,"").value.toLongOrNull()}
    SettingsSection(uiString(R.string.pref_termux_environment)){
        SettingsAction(uiString(R.string.pref_scan_termux_storage),if(waiting)uiString(R.string.pref_waiting_for_termux_1198) else if(timedOut)uiString(R.string.pref_termux_timed_out_check_the_connection) else message,enabled=!waiting){
            note=""
            if(ctx.checkSelfPermission(permission)==android.content.pm.PackageManager.PERMISSION_GRANTED)launch("scan") else grant.launch(permission)
        }
        termuxStorage.forEach {(key,title)->StorageRow(uiString(title),sizes[key],ctx,!waiting){confirm=key}}
    }
    SettingsSection(uiString(R.string.pref_uninstall_and_clear_data)){
        SettingsInfo(uiString(R.string.pref_aide_data),uiString(R.string.pref_clearing_data_or_uninstalling_removes_settings))
        SettingsInfo(uiString(R.string.pref_separate_storage),uiString(R.string.pref_clean_termux_downloads_here_before_removing))
        SettingsLink("device",uiString(R.string.pref_manage_termux_storage)){runCatching {ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            android.net.Uri.parse("package:com.termux")))}.onFailure {note=uiString(R.string.pref_termux_not_found)}}
        SettingsLink("files",uiString(R.string.pref_open_downloads)){runCatching {ctx.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))}
            .onFailure {note=uiString(R.string.pref_download_manager_not_found)}}
    }
    DialogRequest(confirm.takeIf(String::isNotEmpty)){target->
        val tool=OptionalTool.entries.firstOrNull {it.name==target}
        val title=tool?.title?.let(::prefLabel) ?: uiString(termuxStorage.getValue(target))
        val detail=when(target){
            "shared"->uiString(R.string.pref_stop_all_builds_first_removes_caches)
            "sdk"->uiString(R.string.pref_removes_command_line_tools_platform_tools)
            "managed"->uiString(R.string.pref_removes_aide_gradle_dependencies_and_distributions)
            else->uiString(R.string.pref_removes_aide_downloads_you_can_download)
        }
        WorkspaceDialog(onDismissRequest={confirm=""},title=uiString(R.string.pref_cleanup_confirm, title),text={Text(detail)},
            confirmButton={WorkbenchButton({
                confirm=""
                if(tool==null)launch(target) else scope.launch {
                    localBusy=true
                    try{
                        withContext(Dispatchers.IO){ToolDownloads.clearStored(ctx,tool)}
                        note=uiString(R.string.pref_cleared)+title
                    }catch(e:Exception){note=e.localizedMessage.orEmpty()}
                    finally{localBusy=false;revision++}
                }
            }){Text(uiString(R.string.pref_confirm_cleanup))}},dismissButton={WorkbenchButton({confirm=""}){Text(uiString(R.string.pref_cancel))}})
    }
}

@Composable private fun StorageRow(title:String,bytes:Long?,ctx:Context,enabled:Boolean,clean:()->Unit){
    top.yukonga.miuix.kmp.basic.BasicComponent(title=title,summary=bytes?.let {Formatter.formatFileSize(ctx,it)} ?: uiString(R.string.pref_not_scanned),
        endActions={WorkbenchButton(clean,enabled=enabled && (bytes ?: 0)>0){Text(uiString(R.string.pref_clear))}})
}
