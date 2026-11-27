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
        if(next.toByteArray().size>512*1024){error="单个文本文件最多可编辑 512 KiB";return}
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
        if(launcher==null) phase("installed","已安装，应用没有可启动的桌面入口")
        else runCatching { context.startActivity(launcher) }
            .onSuccess { phase("installed","已安装并启动 $pkg") }
            .onFailure { phase("installed","已安装，启动失败 · "+it.localizedMessage) }
    }
    val installer=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if(result.resultCode==Activity.RESULT_OK) launchInstalled()
        else phase("stopped","系统安装未完成，可重试安装")
    }
    val unknownSources=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(pm.canRequestPackageInstalls()) phase("ready","继续安装已签名 APK")
        else phase("stopped","请允许 AIDE 安装应用后重试")
    }
    LaunchedEffect(state,foreground) {
        if(state!="ready" || !foreground)return@LaunchedEffect
        // Run the installation outside this effect, since changing phase cancels the effect.
        scope.launch {
            if(prefs.getString("rebuildState","")!="ready")return@launch
            phase("installing","正在安装已签名 APK")
            try {
                val signed=pm.getPackageArchiveInfo(ws.rebuiltApk.path,PackageManager.GET_SIGNING_CERTIFICATES) ?: error("找不到已签名 APK")
                check(signed.packageName!=context.packageName) { "请使用不同于 AIDE 的包名" }
                val installed=try {pm.getPackageInfo(signed.packageName,PackageManager.GET_SIGNING_CERTIFICATES)}catch(_:PackageManager.NameNotFoundException){null}
                check(installed==null || installed.signingInfo?.apkContentsSigners?.toSet()==signed.signingInfo?.apkContentsSigners?.toSet()) {
                    "设备上的同名应用签名不同。可修改清单中的包名并使用完整 Activity 类名，再回编译安装。"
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
            } catch(e:Exception){ phase("stopped",e.localizedMessage ?: "安装失败") }
        }
    }
    LaunchedEffect(state) {
        if(state in setOf("building","decoding")){
            val id=prefs.getString("rebuildId","")
            delay((prefs.getLong("rebuildStarted",0)+16*60_000-System.currentTimeMillis()).coerceAtLeast(0))
            synchronized(prefs) {
                if(state==prefs.getString("rebuildState","") && prefs.getString("rebuildId","")==id)
                    phase("failed","等待 Termux 超时，请重试")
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
        if(ok)start() else {setup=true;error="请授权 AIDE 运行 Termux 命令"}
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
                ActionIcon("back","返回"){back()}
                Text(if(path.isEmpty())"编辑与回编译" else path.substringAfterLast('/'),Modifier.weight(1f),maxLines=1,
                    overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleLarge)
                if(path.isNotEmpty() && loaded){
                    ActionIcon("search","查找替换",!working && !saving){command=true}
                    WorkbenchButton({saveThen {}},enabled=dirty && !saving){Text("保存")}
                }
                if((path.isEmpty() || state=="failed") && rebuildJob.isNotBlank()){
                    val active=state=="decoding" || state=="building"
                    TerminalAction(TerminalSource("Apktool",status,rebuildJob,active){
                        if(active)File(ws.rebuildTransfer(rebuildJob),"rebuild.log") else File(ws.decodedApk.parentFile,"rebuild.log")
                    })
                }
            }
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            if(status.isNotBlank())Text(status,maxLines=3,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall)
            if(working)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(ws.hasSplits)Text("此项目包含分包。请导入独立 APK 以编辑并回编译。")
            else Row(verticalAlignment=Alignment.CenterVertically) {
                WorkbenchButton({run()},enabled=!working && !saving && (path.isEmpty() || loaded),emphasis=WorkbenchEmphasis.Primary){
                    Text(if(decoded)"回编译并运行" else "准备编辑工作区")
                }
                if(state=="stopped" && ws.rebuiltApk.isFile) WorkbenchButton({phase("ready","重试安装")}){Text("重试安装")}
                if(decoded && path.isEmpty())WorkbenchButton({newPath="";add=true},enabled=!working){Text("新建资源")}
            }
            if(setup)WorkbenchButton(settingsPage){Text("前往 Termux 设置")}
            if(path.isNotEmpty() && loaded){
                Text(path,style=MaterialTheme.typography.labelSmall,maxLines=2)
                if(!working && !saving)SourceEditor(path,source,::editContent,14,true,4,jump,actions={
                    ActionIcon("undo","撤销编辑",edits.canUndo(source)){source=edits.undo(source);dirty=true}
                    ActionIcon("redo","重做编辑",edits.canRedo(source)){source=edits.redo(source);dirty=true}
                }){jump=null}
            }else if(decoded && path.isEmpty()){
                Field(query,{query=it},"搜索资源或 Smali")
                val shown=remember(files,query){files.filter {it.contains(query,true)}}
                LazyColumn {items(shown,key={it}){name->
                    ListItem(headlineContent={Text(name.substringAfterLast('/'))},supportingContent={Text(name,maxLines=2)},
                        modifier=Modifier.clickable(enabled=!working){error="";path=name})
                }}
            }
        }
    }
    DialogWhen(command){EditorCommandDialog("查找替换",path,source,{command=false},{jump=it},::editContent)}
    DialogWhen(add){WorkspaceDialog(onDismissRequest={add=false},title="新建文本资源",text={Field(newPath,{newPath=it},"路径，如 assets/index.html")},
        dismissButton={WorkbenchButton({add=false}){Text("取消")}},confirmButton={WorkbenchButton({
            scope.launch {
                try {
                    require(newPath !in files && (newPath.startsWith("res/") || newPath.startsWith("assets/")) && editableApkPath(newPath)){"请输入尚未使用的文本资源路径"}
                    withContext(Dispatchers.IO){ws.saveApkEdit(newPath,"")}
                    revision++;path=newPath;add=false
                }catch(e:Exception){add=false;error=e.localizedMessage.orEmpty()}
            }
        }){Text("创建")}})}

}
