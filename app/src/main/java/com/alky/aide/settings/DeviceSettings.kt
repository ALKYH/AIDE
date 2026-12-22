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
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku
import java.io.File

@Composable internal fun DeviceSettings(settings:SharedPreferences) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var selected by pref(settings,"deviceMode",DeviceMode.STANDARD.name)
    val mode=DeviceMode.from(selected)
    var quick by pref(settings,"quickInstall","开")
    var launch by pref(settings,"launchInstalled","开")
    var logs by pref(settings,"deviceLogs","开")
    var feedback by remember(mode){mutableStateOf("")}
    var probing by remember(mode){mutableStateOf(false)}
    var state by remember {mutableStateOf("")}
    if(mode==DeviceMode.SHIZUKU)DisposableEffect(Unit) {
        fun refresh(){state=DeviceAccess.brokerStatus()}
        val received=Shizuku.OnBinderReceivedListener {refresh()}
        val dead=Shizuku.OnBinderDeadListener {refresh()}
        val permission=Shizuku.OnRequestPermissionResultListener {code,grant->
            if(code==4201){refresh();feedback=if(grant==0)"授权成功" else "授权被拒绝"}
        }
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead);Shizuku.addRequestPermissionResultListener(permission);refresh()
        onDispose {Shizuku.removeBinderReceivedListener(received);Shizuku.removeBinderDeadListener(dead);Shizuku.removeRequestPermissionResultListener(permission)}
    }
    SettingsSection("安装方式"){
    SettingsChoice("运行方式",DeviceMode.entries.map {it.title},mode.title){title->selected=DeviceMode.entries.first {it.title==title}.name}
    PanelSwap(mode){shown->Column {when(shown){
        DeviceMode.STANDARD->SettingsInfo("安装确认","由 Android 系统显示安装提示")
        DeviceMode.SHIZUKU->{
            SettingsInfo("Shizuku 状态",state)
            Column {
                SettingsAction("请求授权",enabled=!state.startsWith("已授权")){runCatching {
                    check(Shizuku.pingBinder() && !Shizuku.isPreV11()){"请先启动 Shizuku"}
                    if(Shizuku.shouldShowRequestPermissionRationale())error("请在 Shizuku 的授权管理中允许 AIDE")
                    Shizuku.requestPermission(4201)
                }.onFailure {feedback=it.localizedMessage.orEmpty()}}
                SettingsLink("device","打开 Shizuku"){runCatching {
                    val manager=context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    context.startActivity(manager ?: Intent(Intent.ACTION_VIEW,Uri.parse("https://shizuku.rikka.app/download/")))
                }.onFailure {feedback=it.localizedMessage.orEmpty()}}
            }
        }
        DeviceMode.ROOT->{
            var showRoot by remember {mutableStateOf(false)}
            if(showRoot)RootBrowser {showRoot=false}
            SettingsAction("浏览根目录","只读 · 不会将系统文件加入项目或发送给助手"){showRoot=true}
            SettingsInfo("授权服务","Root Shizuku、Sui 或设备的 su 管理器")
            SettingsAction(if(probing)"正在检测…" else "检测 Root 授权",enabled=!probing){probing=true;scope.launch {
                try {feedback=DeviceAccess.verifyRoot(context)}catch(e:Exception){feedback="Root 不可用 · "+e.localizedMessage}
                finally {probing=false}
            }}
        }
    }}}
    }
    PanelExpansion(mode!=DeviceMode.STANDARD){
        SettingsSection("项目调试"){
            ToggleRow("快速安装项目 APK",quick=="开"){quick=if(it)"开" else "关"}
            if(quick=="开")ToggleRow("安装后启动应用",launch=="开"){launch=if(it)"开" else "关"}
            ToggleRow("项目运行日志",logs=="开"){logs=if(it)"开" else "关"}
        }
    }
    if(feedback.isNotEmpty())SettingsCard {SettingsInfo("检测结果",feedback)}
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
