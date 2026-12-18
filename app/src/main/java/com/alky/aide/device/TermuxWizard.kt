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
    val intent=context.packageManager.getLaunchIntentForPackage("com.termux") ?: error("请先安装并打开 Termux")
    val command="""mkdir -p ~/.termux && (grep -qx 'allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null || printf '\nallow-external-apps=true\n' >> ~/.termux/termux.properties) && termux-reload-settings"""
    context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Termux 配置",command))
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
        if(context.packageManager.canRequestPackageInstalls())install() else feedback("允许 AIDE 安装应用后可继续，也可以稍后设置。")
    }
    WorkbenchButton({
        try {
            if(largePages)context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/apps/details?id=com.termux")))
            else if(context.packageManager.canRequestPackageInstalls())install()
            else sources.launch(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+context.packageName)))
        }catch(e:Exception){feedback(e.localizedMessage.orEmpty())}
    },enabled=!preparing,emphasis=WorkbenchEmphasis.Primary){Text(if(largePages)"获取兼容版 Termux" else if(preparing)"正在准备安装包…" else "下载并安装完整 Termux")}
}

@Composable
fun TermuxWizard(ws:Workspace,sdk:String,actionLabel:String="安装 SDK 和工具链",setup:()->Unit) {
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
        if(ok){resume++}else feedback="请在系统设置中授予 Termux 命令权限。"
    }
    LaunchedEffect(ws,sdk,resume,allowed){if(version!=null && allowed)probe()}
    LaunchedEffect(job,state){
        if(job.isNotBlank())expireGuideRequest(guide,job,state)
        else if(version!=null && allowed && (state=="verify" || checkedSdk.isNotBlank() && checkedSdk!=sdk))probe()
    }
    val waiting=state in setOf("checking","installing")
    val summary=when {
        version==null->"尚未安装完整 Termux"
        !allowed->"尚未授予 Termux 命令权限"
        checkedSdk!=sdk || state=="checking"->"正在检测 SDK $sdk"
        state=="ready"->"构建环境已就绪"
        state=="missing"->"待配置 · $info"
        state=="blocked"->info.ifBlank {"Termux 未返回环境信息"}
        state=="installing"->"正在配置工具链"
        else->"等待检测"
    }
    val current=details.takeIf {allowed && checkedSdk==sdk}.orEmpty()
    val source=TerminalSource("构建环境",listOf(summary,current).filter(String::isNotBlank).joinToString("\n"),job)
    PageTerminalOutput(source)
    TermuxInstallation(context)
    SettingsSection("完整 Termux · 编译与包管理"){
        SettingsInfo("Termux",version?.let {"已安装 $it"} ?: if(largePages)"请安装支持 16 KB 内存页的 Google Play 版" else "可从 F-Droid 下载稳定版")
        if(version==null)SettingsForm {InstallTermuxAction(context,largePages){feedback=it}}
        else if(largePages && version?.startsWith("0.1")==true)
            SettingsLink("device","查看兼容版本","首次启动提示 bootstrap 失败时可使用 Google Play 版"){compatibleEdition()}
        SettingsLink("book","来源、许可证与源码","F-Droid"){context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://f-droid.org/packages/com.termux/")))}
    }
    if(version!=null)SettingsSection("构建环境"){
        SettingsInfo("检测状态",summary)
        EnvironmentDetails(current)
        SettingsAction(if(allowed)"刷新环境" else "授权检测",enabled=!waiting){if(allowed)probe() else grant.launch(termuxPermission)}
        if(!allowed || state=="blocked")SettingsAction("复制配置并打开 Termux","首次配置时，在 Termux 中粘贴并回车"){
            runCatching {openTermuxConfiguration(context)}.onFailure {feedback=it.localizedMessage.orEmpty()}
        }
        SettingsAction(actionLabel,click=setup)
    }
    if(feedback.isNotBlank())SettingsCard {SettingsInfo("操作结果",feedback)}
}

@Composable internal fun EnvironmentDetails(details:String){
    details.lineSequence().filter(String::isNotBlank).forEach {line->
        val label=line.substringBefore(" · ")
        val value=line.substringAfter(" · ","").trim()
        if(label==line)SettingsInfo("检测信息",line) else SettingsInfo(label,value.ifBlank {"未返回版本"})
    }
}
