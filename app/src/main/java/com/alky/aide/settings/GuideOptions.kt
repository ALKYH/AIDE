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
            codexLibraryPage -> CodexLibrarySettings(open)
            runtimePackagesPage -> RuntimePackagesSettings(ws,settings,open)
            "工具链下载" -> ToolMaintenance {open(terminalPage)}
            reviewPage,reviewOverridesPage,reviewLogPage -> ToolReviewSettings(settings,page,open)
            "Termux" -> GuideTerminal(ws)
            toolGrantsPage -> ToolGrantSettings(settings)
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
        RadioButtonPreference(title=prefLabel(offlineModel),summary=uiString(R.string.pref_browse_files_create_reports_or_run),
            selected=local,onClick={current=offlineModel})
    }
    SettingsSection(uiString(R.string.pref_online_model)) {
        ModelEngine.entries.forEach { option ->
            val active=!local && engine==option.name
            val support=when {
                option==ModelEngine.Native -> uiString(R.string.pref_chat_completions_built_in)
                bundled -> uiString(R.string.pref_responses_built_in_rust_engine)
                pack==null -> uiString(R.string.pref_codex_is_unavailable_for_this_architecture)
                CodexRuntime.installed(context,pack) -> uiString(R.string.pref_responses_rust_engine_installed)
                context.includesExtensions() -> uiString(R.string.aide_included_codex)
                else -> uiString(R.string.pref_responses_about_mib_on_first_use, pack.archive.size/1048576)
            }
            RadioButtonPreference(title=option.title,selected=active,
                summary=if(active)uiString(R.string.pref_edit_connection, current) else support,
                enabled=option==ModelEngine.Native || bundled || pack!=null,
                onClick={open(option.title)})
        }
    }
    GuideNote("lock",uiString(R.string.pref_enter_an_https_endpoint_key_and))
    var suggest by pref(settings,"chatSuggestions","开")
    PanelExpansion(!local) {
        SettingsCard {
            SettingsSwitch(uiString(R.string.pref_input_suggestions),suggest=="开",summary=uiString(R.string.pref_send_short_drafts_and_recent_chat)) {
                suggest=if(it)"开" else "关"
            }
        }
    }
}

@Composable internal fun GuideAssistant(settings: SharedPreferences, knowledge: KnowledgeStore, open: (String) -> Unit) {
    GuideLibrary(knowledge.skills,uiString(R.string.pref_custom_skills),uiString(R.string.pref_match_automatically_or_type_name),
        uiString(R.string.pref_let_the_assistant_manage_skills),"skill",uiString(R.string.pref_create_or_import_skills)) { open(skillsPage) }
    GuideLibrary(knowledge.memory,uiString(R.string.pref_long_term_memory),uiString(R.string.pref_use_preferences_across_chats_auto_save),
        uiString(R.string.pref_manage_memory_automatically),"book",uiString(R.string.pref_view_and_edit_memories)) { open(memoryPage) }
    var trace by pref(settings,"trace","开")
    SettingsCard {
        SettingsSwitch(uiString(R.string.pref_show_tool_history),trace=="开") {
            trace=if(it)"开" else "关"
        }
    }
    val model by pref(settings,"model","")
    val selected by pref(settings,"chatModel",model.ifBlank {offlineModel})
    if(selected==offlineModel) GuideNote("info",uiString(R.string.pref_connect_an_online_model_to_use))
}

@Composable internal fun GuideWorkspace(ws: Workspace, settings: SharedPreferences, open: (String) -> Unit) {
    StorageSettings(ws,canMove=false,newProjectsOnly=true)
    SettingsCard {
        SettingsLink("code",uiString(R.string.pref_editor),uiString(R.string.pref_font_size_indentation_and_inline_completion)) { open("编辑器") }
        ExecutionAccessPicker(settingsPage=true)
        SettingsLink("lock",prefLabel(reviewPage),uiString(R.string.pref_approval_rules_and_history)){open(reviewPage)}
        SettingsLink("device",uiString(R.string.pref_phone_use),uiString(R.string.pref_main_and_virtual_displays, prefLabel(settings.phoneAccess()))) {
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
        SettingsSwitch(uiString(R.string.pref_task_notifications),alerts=="开" && allowed,
            summary=if(allowed)uiString(R.string.pref_get_notified_when_tasks_finish_fail) else uiString(R.string.pref_allow_notifications_to_receive_task_alerts_225)) { on ->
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
        engine=="CPython" -> uiString(R.string.pref_install_cpython_first)
        else -> uiString(R.string.pref_built_in_micropython)
    }
    SettingsCard {
        PythonPermission(settings)
        SettingsSwitch(uiString(R.string.pref_keep_virtual_files_between_runs),persist=="开") {
            persist=if(it)"开" else "关"
        }
    }
    SettingsSection(uiString(R.string.aide_components)){
        SettingsLink("tiles",prefLabel(codexLibraryPage),uiString(R.string.aide_codex_summary)){open(codexLibraryPage)}
        SettingsLink("mic",prefLabel(speechPage),uiString(R.string.aide_speech_summary)){open(speechPage)}
        SettingsLink("code",uiString(R.string.pref_python_extensions),uiString(R.string.pref_libraries_and_project_tools, runtime)) { open(pythonExtensionsPage) }
        SettingsLink("release",uiString(R.string.pref_toolchain_downloads),uiString(R.string.pref_get_or_update_termux_jadx_and)){open("工具链下载")}
        SettingsLink("term",prefLabel(runtimePackagesPage),uiString(R.string.pref_check_and_install_node_js_rust)){open(runtimePackagesPage)}
        SettingsLink("term",prefLabel(terminalPage),uiString(R.string.pref_bash_termux_and_installation_access)) { open(terminalPage) }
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
            SettingsChoice(uiString(R.string.pref_project_toolchain),listOf(prefLabel(unboundTitle))+schemes.map {it.name},selected?.name ?: prefLabel(unboundTitle),
                summary=when {
                    job.isNotEmpty() -> uiString(R.string.pref_switch_in_chat_after_the_run)
                    selected==null -> null
                    else -> selected.engine.title
                },enabled=job.isEmpty()) { label ->
                val id=schemes.firstOrNull {it.name==label}?.id ?: unboundScheme
                if(project.getString("scheme.job","").isNullOrBlank())
                    project.edit().putString("scheme.selection",id).apply()
            }
            SettingsLink("skill",uiString(R.string.pref_generate_your_toolchain),uiString(R.string.pref_finish_setup_to_design_a_toolchain),
                enabled=job.isEmpty(),open=generate)
        }
    } else GuideNote("info",uiString(R.string.pref_select_or_generate_a_build_toolchain))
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
        SettingsLink("release",uiString(R.string.pref_install_project_apk),if(allowed)uiString(R.string.pref_system_installer_allowed) else uiString(R.string.pref_only_needed_to_install_apps),!allowed) {
            host.openGuideSettings(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,android.net.Uri.parse("package:"+host.packageName)))
        }
    }
    TermuxWizard(ws,sdk,uiString(R.string.pref_set_up_build_tools_241),requireGrant=true) {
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
        android.widget.Toast.makeText(this,uiString(R.string.pref_grant_access_in_system_settings),android.widget.Toast.LENGTH_SHORT).show()
    }.isSuccess
}
