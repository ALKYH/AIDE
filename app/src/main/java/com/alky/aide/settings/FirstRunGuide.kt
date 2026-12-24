package com.alky.aide

import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable internal fun FirstRunGuide(ws:Workspace,guide:SharedPreferences,modifier:Modifier,
    logoModifier:Modifier=Modifier,finish:(generate:Boolean)->Unit){
    val host=LocalActivity.current as ComponentActivity
    var stepValue by pref(guide,"step","0")
    val step=stepValue.toIntOrNull()?.coerceIn(0,2) ?: 0
    val scope=rememberCoroutineScope()
    var resume by remember {mutableIntStateOf(0)}
    DisposableEffect(host){
        val observer=LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_RESUME)resume++}
        host.lifecycle.addObserver(observer)
        onDispose {host.lifecycle.removeObserver(observer)}
    }
    val installed=remember(resume){runCatching {host.packageManager.getPackageInfo("com.termux",0).versionName}.getOrNull()}
    val allowed=remember(resume){host.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED}
    val installAllowed=remember(resume){host.packageManager.canRequestPackageInstalls()}
    val largePages=remember {android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)>4096}
    var note by rememberSaveable {mutableStateOf("")}
    val settings=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){resume++}
    val command=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        guide.edit().putBoolean("commandAsked",true).apply()
        note=if(ok)"" else "可以稍后授权，文件编辑和 Git 仍可使用。"
        resume++
    }
    fun grant(){
        try {
            if(guide.getBoolean("commandAsked",false) && !host.shouldShowRequestPermissionRationale(termuxPermission))
                settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+host.packageName)))
            else command.launch(termuxPermission)
        }catch(e:Exception){note=e.localizedMessage.orEmpty()}
    }
    val sdk=ws.preferences.getString("compileSdk","37.2").takeIf {it in setOf("36","37.2")} ?: "37.2"
    val env by pref(guide,"envState","")
    val info by pref(guide,"envInfo","")
    val details by pref(guide,"envDetails","")
    fun environment(install:Boolean){scope.launch(Dispatchers.IO){ws.guideCommand(install,sdk)}}
    LaunchedEffect(step,resume,allowed,installed){
        if(step==1 && allowed && installed!=null)environment(false)
    }
    LaunchedEffect(step,env){
        if(step==1 && env=="verify" && allowed)environment(false)
        val job=guide.getString("envJob",null)
        if(job!=null)expireGuideRequest(guide,job,env)
    }
    fun go(to:Int){note="";stepValue=to.toString()}
    val sourceProject=ws.preferences.getString("projectType","")!="apk"
    val catalog by pref(ws.preferences,"scheme.catalog","[]")
    val schemes=remember(catalog,step==2){
        if(step==2)runCatching {schemeCatalog(catalog)}.getOrDefault(builtinSchemes) else builtinSchemes
    }
    val saved by pref(ws.preferences,"scheme.selection","android")
    var choice by rememberSaveable(ws.projectId,saved){mutableStateOf(saved)}
    val selected=schemes.firstOrNull {it.id==choice} ?: schemes.first()
    val job by pref(ws.preferences,"scheme.job","")
    val canChoose=sourceProject && job.isEmpty()
    fun leave(generate:Boolean=false){
        if(step==2 && canChoose && !generate && selected.id!=saved)
            ws.preferences.edit().putString("scheme.selection",selected.id).apply()
        guide.edit().remove("step").apply()
        finish(generate)
    }
    val backProgress=rememberBackPreview(step>0){go(step-1)}
    val titles=listOf("准备你的工作区","连接构建环境","生成你的工具链")
    val subtitles=listOf("编辑和 Git 可以直接使用。构建和安装应用时，需要以下权限。",
        "命令行可按需部署内置 Bash。编译 Kotlin 项目需要完整 Termux、JDK 和 Android SDK。","选用现有方案，或让助手按需生成。之后可在「产出 → 构建 → 工具链」切换。")
    MiuixPanelStyle {Surface(modifier.backPreview(backProgress),color=MaterialTheme.colorScheme.surface){
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal=24.dp),
            horizontalAlignment=Alignment.CenterHorizontally){
            Row(Modifier.widthIn(max=480.dp).fillMaxWidth(),horizontalArrangement=Arrangement.End){
                TerminalAction(TerminalSource("设置引导",details.ifBlank {info}))
            }
            Column(Modifier.weight(1f).widthIn(max=480.dp).fillMaxWidth().verticalScroll(key(step){rememberScrollState()}),
                horizontalAlignment=Alignment.CenterHorizontally){
                Spacer(Modifier.height(4.dp))
                AideWordmark(logoModifier.size(104.dp,30.dp))
                Spacer(Modifier.height(28.dp))
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    repeat(3){i->Box(Modifier.size(if(i==step)32.dp else 12.dp,4.dp).clip(CircleShape)
                        .background(if(i<=step)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))}
                }
                Spacer(Modifier.height(28.dp))
                PanelSwap(step,direction={from,to->to.compareTo(from)}){page->
                    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Text(listOf("1 / 3   设备权限","2 / 3   开发环境","3 / 3   构建方案")[page],
                            style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                        Text(titles[page],Modifier.semantics {heading()},style=MaterialTheme.typography.headlineMedium)
                        Text(subtitles[page],style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(2.dp))
                        when(page){
                            0->{
                                GuideItem("release","安装项目 APK",if(installAllowed)"已允许系统安装器接收 AIDE 的 APK" else "允许 AIDE 打开系统安装器"){
                                    if(installAllowed)Glyph("check",20,"已允许") else WorkbenchButton({
                                        runCatching {settings.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+host.packageName)))}
                                            .onFailure {note=it.localizedMessage.orEmpty()}
                                    }){Text("去开启")}
                                }
                                GuideItem("term","运行 Termux 命令",when{installed==null->"仅使用完整 Termux 时需要";allowed->"已允许 AIDE 调用构建工具";else->"允许 AIDE 提交构建和分析任务"}){
                                    if(allowed)Glyph("check",20,"已授权") else if(installed!=null)WorkbenchButton(::grant){Text("授权")}
                                }
                            }
                            1->{
                                if(TermuxRuntime.supported(host))SettingsCard {TermuxAccess(host)}
                                if(installed==null){
                                    GuideItem("term","完整 Termux · 可选",if(largePages)"此设备需要支持 16 KB 内存页的版本。" else "下载 F-Droid 版，由系统确认安装。"){}
                                    InstallTermuxAction(host,largePages){note=it}
                                }else if(!allowed){
                                    GuideItem("term","Termux $installed","已安装，授权后可检测构建环境。"){WorkbenchButton(::grant){Text("授权")}}
                                }else{
                                    val description=when(env){
                                        "ready"->"JDK、aapt2、SDK $sdk 和共享存储已就绪"
                                        "missing"->"待配置："+info
                                        "checking"->"正在检查手机上的构建工具…"
                                        "installing"->"请在 Termux 中完成安装及 SDK 许可确认。"
                                        "blocked"->if("allow-external-apps" in info)"请先允许 Termux 接收 AIDE 命令，再重新检测。" else "检测未完成，请检查终端提示后重试。"
                                        else->"准备检测 SDK $sdk"
                                    }
                                    GuideItem("term","Termux $installed",description){
                                        if(env=="ready")Glyph("check",20,"环境已就绪")
                                    }
                                    if(details.isNotBlank())Text(details,style=MaterialTheme.typography.bodySmall)
                                    if(env=="checking" || env=="installing")LinearProgressIndicator(Modifier.fillMaxWidth())
                                    if(env=="missing"){
                                        Text("将在 Termux 下载缺少的组件，请按终端提示确认 SDK 许可。Gradle 由项目在首次构建时下载。",style=MaterialTheme.typography.bodySmall)
                                        WorkbenchButton({environment(true)},emphasis=WorkbenchEmphasis.Primary){Text("配置构建工具")}
                                    }
                                    if(env=="blocked"){
                                        Text("点下方按钮，进入 Termux 后长按粘贴并回车，然后返回引导。",style=MaterialTheme.typography.bodyMedium)
                                        WorkbenchButton({runCatching {openTermuxConfiguration(host)}.onFailure {note=it.localizedMessage.orEmpty()}},emphasis=WorkbenchEmphasis.Secondary){Text("复制配置并打开 Termux")}
                                        if(largePages)WorkbenchButton({
                                            runCatching {host.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/apps/details?id=com.termux")))}
                                                .onFailure {note=it.localizedMessage.orEmpty()}
                                        }){Text("终端启动失败？查看 16 KB 兼容版")}
                                        if(info.isNotBlank()){
                                            var details by remember {mutableStateOf(false)}
                                            WorkbenchButton({details=!details}){Text(if(details)"收起详情" else "查看检测详情")}
                                            if(details)Text(info,style=MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    if(env !in setOf("checking","installing"))WorkbenchButton({environment(false)}){Text("重新检测")}
                                }
                            }
                            else->if(!sourceProject){
                                GuideItem("files","切换到源码项目","在源码项目的「产出 → 构建」中选择或生成工具链。"){}
                            }else{
                                SettingsCard {
                                    SettingsChoice("现有方案",schemes.map {it.name},selected.name,enabled=canChoose,
                                        startAction={Box(Modifier.padding(end=12.dp)){Glyph("tools",20)}}){name->
                                        choice=schemes.first {it.name==name}.id
                                    }
                                    val steps=selected.steps.joinToString(" → "){it.title}
                                    SettingsInfo(selected.engine.title,steps.ifBlank {"选择构建模板，配置签名并生成 APK。"},"play")
                                }
                                SettingsCard {
                                    SettingsLink("skill","AI 生成方案","进入对话，和助手一起确定构建步骤、产物与面板布局。",enabled=canChoose){leave(true)}
                                }
                                Text(if(canChoose)"选择现有方案无需联网。生成新方案需配置在线模型，保存后不会自动执行。"
                                    else "工具链正在运行，完成后可在产出页切换方案。",style=MaterialTheme.typography.bodySmall,
                                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if(note.isNotBlank())Text(note,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
            Column(Modifier.widthIn(max=480.dp).fillMaxWidth().padding(vertical=8.dp)){
                WorkbenchButton({if(step==2)leave() else go(step+1)},Modifier.fillMaxWidth().heightIn(min=48.dp),emphasis=WorkbenchEmphasis.Primary){
                    Text(if(step==2)if(guide.getBoolean("complete",false))"完成设置" else "开始使用" else "下一步")
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    if(step>0)WorkbenchButton({go(step-1)}){Text("上一步")} else Spacer(Modifier.width(1.dp))
                    if(step<2)WorkbenchButton({leave()}){Text("稍后设置")}
                }
            }
        }
    }
}}

@Composable private fun GuideItem(icon:String,title:String,detail:String,action:@Composable ()->Unit){
    SettingsCard {
        top.yukonga.miuix.kmp.basic.BasicComponent(title=title,summary=detail,
            startAction={Box(Modifier.padding(end=12.dp)){Glyph(icon,20,tint=MaterialTheme.colorScheme.primary)}},
            endActions={action()})
    }
}
