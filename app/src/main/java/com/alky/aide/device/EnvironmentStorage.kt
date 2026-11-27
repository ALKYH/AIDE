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
    "sdk" to "Android SDK 工具与平台",
    "managed" to "AIDE 专用 Gradle 缓存",
    "shared" to "Termux 共享 Gradle 缓存"
)
private fun storagePrefs(ctx:Context)=ctx.getSharedPreferences("environment-storage",Context.MODE_PRIVATE)

private fun Workspace.storageCommand(target:String){
    require(target=="scan" || target in termuxStorage)
    val store=storagePrefs(context)
    val id=UUID.randomUUID().toString()
    synchronized(store){
        val active=store.getString("request","").orEmpty()
        check(active.isEmpty() || System.currentTimeMillis()-store.getLong("started",0)>180000){"已有空间操作正在进行"}
        store.edit().putString("request",id).putString("target",target).putLong("started",System.currentTimeMillis())
            .putString("message",if(target=="scan")"正在统计 Termux 空间…" else "正在清理…").commit()
    }
    try {
        val script=context.assets.open("environment-storage.sh").bufferedReader().use {it.readText().replace("\r\n","\n")}
        dispatchTermux(id,"target="+target+"\n"+script,false,"开发环境空间",callbackHost="environment-storage")
    } catch(e:Exception){
        store.edit().remove("request").putString("message",e.localizedMessage ?: "Termux 未能启动").apply()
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
                    .ifBlank {"Termux 未完成操作，请重新扫描。"}
            }
            val counts=result.getString("stdout").orEmpty().lineSequence().associate {
                it.substringBefore(' ') to it.substringAfter(' ',"").trim().toLongOrNull()
            }
            val keys=if(target=="scan")termuxStorage.keys else setOf(target)
            for(key in keys){
                val bytes=requireNotNull(counts[key]){"统计结果不完整，请重新扫描"}
                require(bytes>=0)
                edit.putString("bytes."+key,if(target=="scan")bytes.toString() else "0")
            }
            val msg=if(target=="scan")"Termux 空间统计已更新" else
                "已清理 "+termuxStorage[target]+" · "+Formatter.formatFileSize(context,counts.getValue(target)!!)
            edit.putString("message",msg)
            if(target=="sdk")context.getSharedPreferences("first-run",0).edit().putString("envState","verify").apply()
        }catch(e:Exception){
            termuxStorage.keys.forEach {edit.remove("bytes."+it)}
            edit.putString("message",e.localizedMessage ?: "请重新扫描")
        }
        edit.apply()
    }
}

@Composable internal fun EnvironmentStorageScreen(ws:Workspace){
    val ctx=ws.context
    val store=remember(ctx){storagePrefs(ctx)}
    val message by pref(store,"message","扫描可查看 SDK 和 Gradle 的实际占用。")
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
        if(ok)launch("scan") else note="需要安装 Termux、允许外部指令，并授予 AIDE 运行命令权限。"
    }
    SettingsSection("AIDE 下载组件"){
        OptionalTool.entries.forEach {tool->
            val bytes=local[tool]
            StorageRow(tool.title,bytes,ctx,enabled=!localBusy && jobs[tool]?.busy!=true){confirm=tool.name}
        }
        if(note.isNotEmpty())SettingsInfo("处理结果",note)
    }
    val sizes=termuxStorage.keys.associateWith {key->pref(store,"bytes."+key,"").value.toLongOrNull()}
    val result=if(waiting)"等待 Termux 返回空间统计…" else if(timedOut)"Termux 未及时回传" else message
    val usage=termuxStorage.mapNotNull {(key,title)->sizes[key]?.let {title+" · "+Formatter.formatFileSize(ctx,it)}}
    PageTerminalOutput(TerminalSource("开发环境空间",(listOf(result)+usage).joinToString("\n"),request))
    SettingsSection("Termux 开发环境"){
        SettingsAction("扫描 Termux 空间",if(timedOut)"Termux 未及时回传，请检查连接后再扫描。" else message,enabled=!waiting){
            note=""
            if(ctx.checkSelfPermission(permission)==android.content.pm.PackageManager.PERMISSION_GRANTED)launch("scan") else grant.launch(permission)
        }
        termuxStorage.forEach {(key,title)->StorageRow(title,sizes[key],ctx,!waiting){confirm=key}}
    }
    SettingsSection("卸载与清除数据"){
        SettingsInfo("AIDE 数据","清除数据或卸载会移除 AIDE 的设置、签名密钥、默认工作区、应用内 APK 和已下载组件。清除数据会保留应用本体；仅清除缓存会保留项目和工具。")
        SettingsInfo("独立存储","要同时释放 Termux 的下载，请在卸载或清除 AIDE 前完成上面的清理。Termux 是独立应用。它的 JDK、软件包和主目录会保留。自选公共工作区、下载目录中的历史工程包、日志、APK 和已安装的作品也会保留。")
        SettingsLink("device","管理 Termux 应用存储"){runCatching {ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            android.net.Uri.parse("package:com.termux")))}.onFailure {note="未找到 Termux"}}
        SettingsLink("files","查看公共下载"){runCatching {ctx.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))}
            .onFailure {note="未找到下载管理器"}}
    }
    DialogRequest(confirm.takeIf(String::isNotEmpty)){target->
        val tool=OptionalTool.entries.firstOrNull {it.name==target}
        val title=tool?.title ?: termuxStorage[target].orEmpty()
        val detail=when(target){
            "shared"->"将移除 Termux 默认 ~/.gradle 下的 caches 和 wrapper/dists。其他 Gradle 工程也使用这些下载，请先结束构建；下次构建可能需要联网。设置、凭据和工程源码会保留。"
            "sdk"->"将移除 pocket-sdk 中的命令行工具、平台工具，以及 AIDE 使用的 Android 36、37.2 平台和构建工具。使用此 SDK 的工程需重新配置环境。"
            "managed"->"将移除 AIDE 专用的 Gradle 依赖缓存和发行包。下次构建时会按需下载。"
            else->"将移除 AIDE 保存的下载文件。下次使用时可重新下载。"
        }
        WorkspaceDialog(onDismissRequest={confirm=""},title="清理"+title+"？",text={Text(detail)},
            confirmButton={WorkbenchButton({
                confirm=""
                if(tool==null)launch(target) else scope.launch {
                    localBusy=true
                    try{
                        withContext(Dispatchers.IO){ToolDownloads.clearStored(ctx,tool)}
                        note="已清理 "+title
                    }catch(e:Exception){note=e.localizedMessage.orEmpty()}
                    finally{localBusy=false;revision++}
                }
            }){Text("确认清理")}},dismissButton={WorkbenchButton({confirm=""}){Text("取消")}})
    }
}

@Composable private fun StorageRow(title:String,bytes:Long?,ctx:Context,enabled:Boolean,clean:()->Unit){
    top.yukonga.miuix.kmp.basic.BasicComponent(title=title,summary=bytes?.let {Formatter.formatFileSize(ctx,it)} ?: "待统计",
        endActions={WorkbenchButton(clean,enabled=enabled && (bytes ?: 0)>0){Text("清理")}})
}
