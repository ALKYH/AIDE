package com.alky.aide

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.edit
import kotlinx.coroutines.*
import java.io.File

@Composable
internal fun ApkEditPage(ws:Workspace,foreground:Boolean,workspaceView:(WorkspaceView)->Unit,settingsPage:()->Unit,close:()->Unit) {
    val prefs=ws.preferences
    val context=ws.context
    val pm=context.packageManager
    val state by pref(prefs,"rebuildState","")
    val status by pref(prefs,"rebuildMessage","")
    val scope=rememberCoroutineScope()
    val working=state in setOf("decoding","building","ready","installing")
    var saving by remember { mutableStateOf(false) }
    var path by rememberSaveable { mutableStateOf("") }
    var loaded by remember(path){mutableStateOf(false)}
    var source by remember(path){mutableStateOf("")}
    var dirty by remember(path){mutableStateOf(false)}
    val edits=remember(path){EditHistory()}
    var query by rememberSaveable { mutableStateOf("") }
    var files by remember { mutableStateOf(emptyList<String>()) }
    var revision by remember { mutableIntStateOf(0) }
    var command by remember { mutableStateOf(false) }
    var jump by remember { mutableStateOf<SourceIssue?>(null) }
    var add by remember { mutableStateOf(false) }
    var newPath by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var setup by remember { mutableStateOf(false) }
    val rebuildJob by pref(prefs,"rebuildId","")
    SideEffect {workspaceView(WorkspaceView("APK · 编辑与回编译",path,dirty,source.take(3200)))}
    fun editContent(next:String){
        if(next.toByteArray().size>512*1024){error=uiString(R.string.extra_apkeditpage_limit);return}
        edits.record(source,next);source=next;dirty=true
    }
    val persistDraft by rememberUpdatedState {
        if(path.isNotEmpty() && loaded && dirty)runCatching {ws.saveApkEdit(path,source)}
            .onSuccess {dirty=false}.onFailure {error=it.localizedMessage.orEmpty()}
    }
    val lifecycle=androidx.activity.compose.LocalActivity.current as androidx.activity.ComponentActivity
    DisposableEffect(ws,lifecycle) {
        val observer=androidx.lifecycle.LifecycleEventObserver {_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE)persistDraft()
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose {lifecycle.lifecycle.removeObserver(observer);persistDraft()}
    }
    fun phase(value:String,message:String) {
        prefs.edit(commit=true){putString("rebuildState",value);putString("rebuildMessage",message)}
    }
    fun launchInstalled(){
        val pkg=prefs.getString("rebuiltPackage",null) ?: return
        val launcher=pm.getLaunchIntentForPackage(pkg)
        if(launcher==null) phase("installed",uiString(R.string.extra_apkeditpage_no_launcher))
        else runCatching { context.startActivity(launcher) }
            .onSuccess { phase("installed",uiString(R.string.extra_apkeditpage_launched, pkg)) }
            .onFailure { phase("installed",uiString(R.string.extra_apkeditpage_launch_failed)+it.localizedMessage) }
    }
    val installer=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if(result.resultCode==Activity.RESULT_OK) launchInstalled()
        else phase("stopped",uiString(R.string.extra_apkeditpage_retry))
    }
    val unknownSources=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(pm.canRequestPackageInstalls()) phase("ready",uiString(R.string.extra_apkeditpage_continue_install))
        else phase("stopped",uiString(R.string.extra_apkeditpage_permission))
    }
    LaunchedEffect(state,foreground) {
        if(state!="ready" || !foreground)return@LaunchedEffect
        // Run the installation outside this effect, since changing phase cancels the effect.
        scope.launch {
            if(prefs.getString("rebuildState","")!="ready")return@launch
            phase("installing",uiString(R.string.extra_apkeditpage_installing))
            try {
                val signed=pm.getPackageArchiveInfo(ws.rebuiltApk.path,PackageManager.GET_SIGNING_CERTIFICATES) ?: error(uiString(R.string.extra_apkeditpage_missing))
                check(signed.packageName!=context.packageName) { uiString(R.string.extra_apkeditpage_id) }
                val installed=try {pm.getPackageInfo(signed.packageName,PackageManager.GET_SIGNING_CERTIFICATES)}catch(_:PackageManager.NameNotFoundException){null}
                check(installed==null || installed.signingInfo?.apkContentsSigners?.toSet()==signed.signingInfo?.apkContentsSigners?.toSet()) {
                    uiString(R.string.extra_apkeditpage_signature)
                }
                val settings=context.getSharedPreferences("studio",0)
                val mode=DeviceMode.from(settings.getString("deviceMode",null))
                val quick=mode!=DeviceMode.STANDARD && settings.getString("quickInstall","开")=="开"
                if(quick && runCatching {DeviceAccess.install(ws,ws.rebuiltApk,mode)}.isSuccess) { launchInstalled();return@launch }
                if(!pm.canRequestPackageInstalls()) {
                    unknownSources.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+context.packageName)))
                } else {
                    val uri=FileProvider.getUriForFile(context,context.packageName+".releases",ws.rebuiltApk)
                    installer.launch(Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri,"application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_RETURN_RESULT,true))
                }
            } catch(e:Exception){ phase("stopped",e.localizedMessage ?: uiString(R.string.extra_apkeditpage_failed)) }
        }
    }
    LaunchedEffect(state) {
        if(state in setOf("building","decoding")){
            val id=prefs.getString("rebuildId","")
            delay((prefs.getLong("rebuildStarted",0)+16*60_000-System.currentTimeMillis()).coerceAtLeast(0))
            synchronized(prefs) {
                if(state==prefs.getString("rebuildState","") && prefs.getString("rebuildId","")==id)
                    phase("failed",uiString(R.string.extra_apkeditpage_timeout))
            }
        }
    }
    val decoded=ws.decodedApk.isFile
    LaunchedEffect(decoded,revision){if(decoded)files=withContext(Dispatchers.IO){ ws.editableApkFiles() }}
    LaunchedEffect(path){
        if(path.isNotEmpty()) try {
            source=withContext(Dispatchers.IO){ws.readApkEdit(path)};loaded=true
        } catch(e:Exception){error=e.localizedMessage.orEmpty();path=""}
    }
    fun saveThen(next:()->Unit) {
        if(saving)return
        if(!dirty){next();return}
        saving=true
        scope.launch {
            try {withContext(Dispatchers.IO){ws.saveApkEdit(path,source)};dirty=false;revision++;next()}
            catch(e:Exception){error=e.localizedMessage.orEmpty()} finally {saving=false}
        }
    }
    fun start(){
        val decode=!ws.decodedApk.isFile
        error="";setup=false
        scope.launch {
            try {withContext(Dispatchers.IO){ws.beginApkRebuild(decode)}}
            catch(e:Exception){error=e.localizedMessage.orEmpty()}
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {ok->
        if(ok)start() else {setup=true;error=uiString(R.string.extra_apkeditpage_termux)}
    }
    fun run(){
        saveThen {
            if(runCatching {pm.getPackageInfo("com.termux",0)}.isFailure) setup=true
            else if(context.checkSelfPermission(termuxPermission)!=PackageManager.PERMISSION_GRANTED) permission.launch(termuxPermission)
            else start()
        }
    }
    fun back(){if(path.isEmpty())close() else saveThen {path=""}}
    val backProgress=rememberBackPreview {back()}
    Surface(Modifier.fillMaxSize().backPreview(backProgress)){
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(horizontal=WorkbenchGutter,vertical=WorkbenchGap),
            verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                ActionIcon("back",uiString(R.string.extra_apkeditpage_back)){back()}
                Text(if(path.isEmpty())uiString(R.string.extra_apkeditpage_edit) else path.substringAfterLast('/'),Modifier.weight(1f),maxLines=1,
                    overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleLarge)
                if(path.isNotEmpty() && loaded){
                    ActionIcon("search",uiString(R.string.extra_apkeditpage_replace),!working && !saving){command=true}
                    WorkbenchButton({saveThen {}},enabled=dirty && !saving){Text(uiString(R.string.extra_apkeditpage_save))}
                }
            }
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            if(status.isNotBlank())Text(status,maxLines=3,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall)
            if(working)LinearProgressIndicator(Modifier.fillMaxWidth())
            if((path.isEmpty() || state=="failed") && rebuildJob.isNotBlank()){
                val active=state=="decoding" || state=="building"
                TaskLog(uiString(R.string.extra_apkeditpage_log),rebuildJob,status,active){
                    if(active)File(ws.rebuildTransfer(rebuildJob),"rebuild.log") else File(ws.decodedApk.parentFile,"rebuild.log")
                }
            }
            if(ws.hasSplits)Text(uiString(R.string.extra_apkeditpage_splits))
            else Row(verticalAlignment=Alignment.CenterVertically) {
                WorkbenchButton({run()},enabled=!working && !saving && (path.isEmpty() || loaded),emphasis=WorkbenchEmphasis.Primary){
                    Text(if(decoded)uiString(R.string.extra_apkeditpage_run) else uiString(R.string.extra_apkeditpage_prepare))
                }
                if(state=="stopped" && ws.rebuiltApk.isFile) WorkbenchButton({phase("ready",uiString(R.string.extra_apkeditpage_again))}){Text(uiString(R.string.extra_apkeditpage_again))}
                if(decoded && path.isEmpty())WorkbenchButton({newPath="";add=true},enabled=!working){Text(uiString(R.string.extra_apkeditpage_resource))}
            }
            if(setup)WorkbenchButton(settingsPage){Text(uiString(R.string.extra_apkeditpage_settings))}
            if(path.isNotEmpty() && loaded){
                Text(path,style=MaterialTheme.typography.labelSmall,maxLines=2)
                if(!working && !saving)SourceEditor(path,source,::editContent,14,true,4,jump,actions={
                    ActionIcon("undo",uiString(R.string.extra_apkeditpage_undo),edits.canUndo(source)){source=edits.undo(source);dirty=true}
                    ActionIcon("redo",uiString(R.string.extra_apkeditpage_redo),edits.canRedo(source)){source=edits.redo(source);dirty=true}
                }){jump=null}
            }else if(decoded && path.isEmpty()){
                Field(query,{query=it},uiString(R.string.extra_apkeditpage_search))
                val shown=remember(files,query){files.filter {it.contains(query,true)}}
                LazyColumn {items(shown,key={it}){name->
                    ListItem(headlineContent={Text(name.substringAfterLast('/'))},supportingContent={Text(name,maxLines=2)},
                        modifier=Modifier.clickable(enabled=!working){error="";path=name})
                }}
            }
        }
    }
    DialogWhen(command){EditorCommandDialog(uiString(R.string.extra_apkeditpage_replace),path,source,{command=false},{jump=it},::editContent)}
    DialogWhen(add){WorkspaceDialog(onDismissRequest={add=false},title=uiString(R.string.extra_apkeditpage_new_text),text={Field(newPath,{newPath=it},uiString(R.string.extra_apkeditpage_path))},
        dismissButton={WorkbenchButton({add=false}){Text(uiString(R.string.extra_apkeditpage_cancel))}},confirmButton={WorkbenchButton({
            scope.launch {
                try {
                    require(newPath !in files && (newPath.startsWith("res/") || newPath.startsWith("assets/")) && editableApkPath(newPath)){uiString(R.string.extra_apkeditpage_unused)}
                    withContext(Dispatchers.IO){ws.saveApkEdit(newPath,"")}
                    revision++;path=newPath;add=false
                }catch(e:Exception){add=false;error=e.localizedMessage.orEmpty()}
            }
        }){Text(uiString(R.string.extra_apkeditpage_create))}})}

}
