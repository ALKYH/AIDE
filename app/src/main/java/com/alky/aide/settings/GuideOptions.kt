package com.alky.aide

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.preference.RadioButtonPreference

private const val terminalPage="终端与构建环境"
private const val speechPage="语音识别"

@Composable internal fun GuideDetail(
    page: String, ws: Workspace, settings: SharedPreferences, knowledge: KnowledgeStore,
    session: ModelSession, open: (String) -> Unit, back: () -> Unit
) {
    val engine=ModelEngine.entries.firstOrNull { it.title==page }
    SettingsPageLayout(page,back) {
        when(page) {
            "编辑器" -> EditorSettings(settings)
            memoryPage -> MemorySettings(knowledge.memory)
            skillsPage -> SkillSettings(knowledge.skills)
            phonePage -> PhoneSettings(settings,open)
            speechPage -> SpeechSettings()
            pythonExtensionsPage -> PythonExtensionsPage(settings,ws.projectId)
            terminalPage -> GuideTerminal(ws)
            else -> {
                val url by pref(settings,"url","")
                val model by pref(settings,"model","")
                val choices by pref(settings,"modelList",model)
                val selected by pref(settings,"chatModel",model.ifBlank {offlineModel})
                val saved by pref(settings,"modelEngine",ModelEngine.Native.name)
                val savedEngine=ModelEngine.entries.firstOrNull { it.name==saved } ?: ModelEngine.Native
                ModelSettings(url,model,choices,selected,savedEngine,session,onLocal={
                    settings.edit().putString("chatModel",offlineModel).apply()
                    back()
                },onClear={
                    settings.clearModelService()
                },guideEngine=engine) { address,id,others,provider ->
                    settings.saveModelService(address,id,others,provider)
                    back()
                }
            }
        }
    }
}

@Composable internal fun GuideModel(settings: SharedPreferences, open: (String) -> Unit) {
    val context = LocalContext.current
    val url by pref(settings,"url","")
    val model by pref(settings,"model","")
    var current by pref(settings,"chatModel",model.ifBlank { offlineModel })
    val engine by pref(settings,"modelEngine",ModelEngine.Native.name)
    val pack=remember(context){CodexRuntime.pack(context)}
    val bundled=remember(context){codexPackaged(context)}
    val local=current==offlineModel || current.isBlank() || url.isBlank()
    SettingsCard {
        RadioButtonPreference(title=offlineModel,summary="离线运行内置指令，查看文件、生成报告或运行 Python。无需密钥。",
            selected=local,onClick={current=offlineModel})
    }
    SettingsSection("在线模型") {
        ModelEngine.entries.forEach { option ->
            val active=!local && engine==option.name
            val support=when {
                option==ModelEngine.Native -> "Chat Completions · 内置，无需下载引擎"
                bundled -> "Responses · 内置 Rust 引擎"
                pack==null -> "当前架构暂无可用的 Codex 引擎包"
                CodexRuntime.installed(context,pack) -> "Responses · Rust 引擎已安装"
                else -> "Responses · 首次连接需下载约 ${pack.archive.size/1048576} MiB"
            }
            RadioButtonPreference(title=option.title,selected=active,
                summary=if(active)"$current · 点击编辑连接" else support,
                enabled=option==ModelEngine.Native || bundled || pack!=null,
                onClick={open(option.title)})
        }
    }
    GuideNote("lock","选择在线引擎后填写 HTTPS 地址、密钥和模型 ID。请求会发给所选服务，可能产生费用。")
    var suggest by pref(settings,"chatSuggestions","开")
    PanelExpansion(!local) {
        SettingsCard {
            SettingsSwitch("输入联想",suggest=="开",summary="将短草稿和最近对话片段发送给模型，生成灰字建议。") {
                suggest=if(it)"开" else "关"
            }
        }
    }
}

@Composable internal fun GuideAssistant(settings: SharedPreferences, knowledge: KnowledgeStore, open: (String) -> Unit) {
    GuideLibrary(knowledge.skills,"自定义技能","按用途匹配，或输入 /名称 调用。",
        "允许助手维护技能","skill","创建或导入技能") { open(skillsPage) }
    GuideLibrary(knowledge.memory,"持久记忆","跨对话引用偏好。自动整理可保存你明确表达的长期偏好。",
        "自动整理记忆","book","查看与编辑记忆") { open(memoryPage) }
    var trace by pref(settings,"trace","开")
    SettingsCard {
        SettingsSwitch("显示工具记录",trace=="开") {
            trace=if(it)"开" else "关"
        }
    }
    val model by pref(settings,"model","")
    val selected by pref(settings,"chatModel",model.ifBlank {offlineModel})
    if(selected==offlineModel) GuideNote("info","接入在线模型后，技能和记忆才会参与对话。")
}

@Composable internal fun GuideWorkspace(ws: Workspace, settings: SharedPreferences, open: (String) -> Unit) {
    StorageSettings(ws,canMove=false,newProjectsOnly=true)
    SettingsCard {
        SettingsLink("code","编辑器","字号、缩进和行内补全") { open("编辑器") }
        ExecutionAccessPicker(settingsPage=true,persistentOnly=true)
        SettingsLink("device","手机操作 · phone-use","${settings.phoneAccess()} · 无障碍与悬浮窗") {
            open(phonePage)
        }
    }
    GuideAlerts(settings)
}

@Composable private fun GuideAlerts(settings: SharedPreferences) {
    val ctx=LocalContext.current
    val manager=remember(ctx){ctx.getSystemService(NotificationManager::class.java)}
    var alerts by pref(settings,"taskAlerts","开")
    var allowed by remember {mutableStateOf(manager.areNotificationsEnabled())}
    var pending by remember {mutableStateOf(false)}
    LifecycleResumeEffect(ctx) {
        allowed=manager.areNotificationsEnabled()
        if(pending && allowed) alerts="开"
        pending=false
        onPauseOrDispose {}
    }
    val request=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ ok ->
        allowed=ok
        alerts=if(ok)"开" else "关"
    }
    SettingsCard {
        SettingsSwitch("任务通知",alerts=="开" && allowed,
            summary=if(allowed)"后台任务完成、失败或需要确认时提醒。" else "未获系统授权，开启后可接收任务提醒。") { on ->
            when {
                !on -> alerts="关"
                allowed -> alerts="开"
                Build.VERSION.SDK_INT>=33 && !settings.getBoolean("askedTaskAlerts",false) -> {
                    settings.edit().putBoolean("askedTaskAlerts",true).apply()
                    request.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                else -> {
                    pending=ctx.openGuideSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE,ctx.packageName))
                }
            }
        }
    }
}

@Composable internal fun GuideTools(ws: Workspace, settings: SharedPreferences, open: (String) -> Unit,
    generate: () -> Unit) {
    var persist by pref(settings,"pythonPersist","开")
    val engine by pref(settings,"pythonEngine","自动")
    var pythonVersion by remember(ws) { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(ws) {
        pythonVersion=runCatching {CPython.installedVersion(ws.context)}.getOrNull()
        onPauseOrDispose {}
    }
    val runtime=when {
        pythonVersion!=null && engine!="MicroPython" -> "CPython $pythonVersion"
        engine=="CPython" -> "请先安装 CPython"
        else -> "内置 MicroPython"
    }
    SettingsCard {
        PythonPermission(settings)
        SettingsSwitch("跨次保留虚拟文件",persist=="开") {
            persist=if(it)"开" else "关"
        }
        SettingsLink("code","Python 扩展","$runtime · 扩展库与项目工具") { open(pythonExtensionsPage) }
        SettingsLink("term",terminalPage,"Bash、Termux 和安装权限") { open(terminalPage) }
    }
    val project=ws.preferences
    val catalog by pref(project,"scheme.catalog","[]")
    val saved by pref(project,"scheme.selection",if(ws.isHello) unboundScheme else "android")
    val job by pref(project,"scheme.job","")
    val source=!ws.isDeviceProject && project.getString("projectType","")!="apk"
    if(source) {
        val schemes=remember(catalog){runCatching {schemeCatalog(catalog)}.getOrDefault(builtinSchemes)}
        val selected=schemes.firstOrNull { it.id==saved }
        SettingsCard {
            SettingsChoice("项目工具链",listOf(unboundTitle)+schemes.map {it.name},selected?.name ?: unboundTitle,
                summary=when {
                    job.isNotEmpty() -> "运行结束后可在「工作流 → 构建」切换"
                    selected==null -> null
                    else -> selected.engine.title
                },enabled=job.isEmpty()) { label ->
                val id=schemes.firstOrNull {it.name==label}?.id ?: unboundScheme
                if(project.getString("scheme.job","").isNullOrBlank())
                    project.edit().putString("scheme.selection",id).apply()
            }
            SettingsLink("skill","生成你的工具链","完成引导，用在线模型设计方案。",
                enabled=job.isEmpty(),open=generate)
        }
    } else GuideNote("info","在源码项目中可选择或生成构建工具链。")
}

@Composable private fun GuideTerminal(ws: Workspace) {
    val host=LocalContext.current
    val scope=rememberCoroutineScope()
    val sdk=ws.preferences.getString("compileSdk","37.2")?.takeIf {it in setOf("36","37.2")} ?: "37.2"
    var allowed by remember {mutableStateOf(host.packageManager.canRequestPackageInstalls())}
    LifecycleResumeEffect(host) {
        allowed=host.packageManager.canRequestPackageInstalls()
        onPauseOrDispose {}
    }
    SettingsCard {
        SettingsLink("release","安装项目 APK",if(allowed)"已允许调用系统安装器" else "仅在安装应用时需要",!allowed) {
            host.openGuideSettings(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,android.net.Uri.parse("package:"+host.packageName)))
        }
    }
    TermuxWizard(ws,sdk,"配置构建工具",requireGrant=true) {
        scope.launch(Dispatchers.IO){ws.guideCommand(true,sdk)}
    }
}

@Composable private fun GuideNote(icon:String, text:String) {
    Row(Modifier.fillMaxWidth().padding(horizontal=7.dp,vertical=4.dp),
        horizontalArrangement=Arrangement.spacedBy(9.dp)) {
        Glyph(icon,17,tint=MaterialTheme.colorScheme.primary)
        Text(text,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun Context.openGuideSettings(intent: Intent): Boolean {
    return runCatching { startActivity(intent) }.onFailure {
        android.widget.Toast.makeText(this,"请在系统设置中手动授权",android.widget.Toast.LENGTH_SHORT).show()
    }.isSuccess
}
