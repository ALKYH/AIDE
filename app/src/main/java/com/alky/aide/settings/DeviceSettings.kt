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
    SettingsSection("目录提权"){
        SettingsChoice("访问方式",DeviceMode.entries.map {it.title},mode.title,
            summary="仅用于手动浏览目录，不会授予助手权限或更改安装方式"){title->
            selected=DeviceMode.entries.first {it.title==title}.name
        }
        PanelSwap(mode){shown->Column {
            if(shown==DeviceMode.STANDARD)SettingsInfo("标准访问","使用系统文件选择器或系统已授权的共享存储")
            else{
                DeviceAuthorization(shown,directory=true)
                SettingsLink("files","浏览根目录",if(shown==DeviceMode.SHIZUKU)
                    "只读 · 仅显示 ADB 用户可访问的目录" else "只读 · 使用 Root 授权查看目录列表"){browsing=true}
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
    SettingsSection("安装方式"){
        SettingsChoice("运行方式",DeviceMode.entries.map {it.title},mode.title){title->
            selected=DeviceMode.entries.first {it.title==title}.name
        }
        PanelSwap(mode){shown->Column {
            if(shown==DeviceMode.STANDARD)SettingsInfo("安装确认","由 Android 系统显示安装提示")
            else DeviceAuthorization(shown,directory=false)
        }}
    }
    PanelExpansion(mode!=DeviceMode.STANDARD){
        SettingsSection("项目调试"){
            ToggleRow("快速安装项目 APK",quick=="开"){quick=if(it)"开" else "关"}
            if(quick=="开")ToggleRow("安装后启动应用",launch=="开"){launch=if(it)"开" else "关"}
            ToggleRow("项目运行日志",logs=="开"){logs=if(it)"开" else "关"}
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
            feedback="服务已断开。重新启动 Shizuku 后若仍未连接，请重新打开 AIDE。"
        }
        val permission=Shizuku.OnRequestPermissionResultListener {code,grant->
            if(code==requestCode){refresh();feedback=if(grant==0)"" else "授权被拒绝，请在 Shizuku 中允许 AIDE"}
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
        SettingsInfo("Shizuku 状态",if(!linked && directory)"未连接。请启动 Shizuku，若已重启服务请重新打开 AIDE。" else status)
        if(!authorized)SettingsAction("请求 Shizuku 授权"){
            runCatching {
                check(Shizuku.pingBinder() && !Shizuku.isPreV11()){"请先启动 Shizuku"}
                if(Shizuku.shouldShowRequestPermissionRationale())error("请在 Shizuku 的授权管理中允许 AIDE")
                Shizuku.requestPermission(requestCode)
            }.onFailure {feedback=it.localizedMessage.orEmpty()}
        }
    }
    if(mode==DeviceMode.SHIZUKU){
        if(directory && authorized && DeviceAccess.rootBroker())
            SettingsInfo("当前为 Root 服务","请在访问方式中明确选择 Root，或将 Shizuku 切换为 ADB 模式")
        SettingsLink("device","打开 Shizuku"){runCatching {
            val manager=context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
            context.startActivity(manager ?: Intent(Intent.ACTION_VIEW,Uri.parse("https://shizuku.rikka.app/download/")))
        }.onFailure {feedback=it.localizedMessage.orEmpty()}}
    }else{
        SettingsAction(if(probing)"正在检测…" else "请求并验证 Root 授权",
            "通过已授权的 Root Shizuku、Sui 或设备的 su 管理器验证 UID 0",enabled=!probing){
            probing=true
            feedback=""
            scope.launch {
                try {feedback=DeviceAccess.verifyRoot(context)}
                catch(e:CancellationException){throw e}
                catch(e:java.io.IOException){feedback="未找到可用的 su。请检查 Root 管理器，或在启动 Root Shizuku 后重新打开 AIDE。"}
                catch(e:Exception){feedback="Root 不可用 · "+e.localizedMessage}
                finally {probing=false}
            }
        }
    }
    if(feedback.isNotEmpty())SettingsInfo("授权结果",feedback)
}

@Composable internal fun ProjectLogButton(ws:Workspace,file:File,mode:DeviceMode){
    var open by remember(file,mode){mutableStateOf(false)}
    var refresh by remember {mutableIntStateOf(0)}
    WorkbenchButton({open=true}){Text("查看项目运行日志")}
    DialogWhen(open){
        var output by remember {mutableStateOf("")}
        var loading by remember {mutableStateOf(true)}
        LaunchedEffect(file,mode,refresh){
            loading=true
            try {output=DeviceAccess.logs(ws,file,mode)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){output="读取失败 · "+e.localizedMessage}
            finally {loading=false}
        }
        WorkspaceDialog(onDismissRequest={open=false},title="项目运行日志",text={
            if(loading)LinearProgressIndicator(Modifier.fillMaxWidth()) else SelectionContainer{
                Text(output,Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={WorkbenchButton({open=false}){Text("关闭")}},dismissButton={WorkbenchButton({refresh++},enabled=!loading){Text("刷新")}})
    }
}
