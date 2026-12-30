package com.alky.aide

import androidx.compose.runtime.Composable

internal const val runtimePage = "运行环境"
internal const val toolCatalogPage = "工具目录"
internal const val taskHistoryPage = "任务记录"
internal const val codexLibraryPage = "Codex 引擎"
internal const val remoteRuntimePage = "远程工作区"
internal const val localShellPage = "内置终端"
internal const val extensionToolsPage = "工具与扩展"
internal const val runtimePackagesPage = "Termux 软件包"

private data class SettingsEntry(val icon:String,val title:String,val summary:Int=0)
private data class PreferenceGroup(val title:Int,val entries:List<SettingsEntry>)

private val mainGroups=listOf(
    PreferenceGroup(R.string.pref_preferences,listOf(
        SettingsEntry("sun","个性化",R.string.pref_theme_colors_motion_and_haptics),
        SettingsEntry("book",languagePage),
        SettingsEntry("code","编辑器"),
        SettingsEntry("chat","对话偏好"))),
    PreferenceGroup(R.string.pref_models_and_context,listOf(
        SettingsEntry("model","模型服务",R.string.pref_native_codex_and_connections),
        SettingsEntry("book",contextPage,R.string.pref_system_prompt_skills_memory_and_usage),
        SettingsEntry("mic","语音识别"))),
    PreferenceGroup(R.string.pref_execution,listOf(
        SettingsEntry("tiles",runtimePage,R.string.pref_interpreters_terminals_builds_and_remote_hosts),
        SettingsEntry("release",extensionToolsPage,R.string.pref_catalog_libraries_and_custom_tools),
        SettingsEntry("device",phonePage,R.string.pref_displays_and_device_permissions))),
    PreferenceGroup(R.string.pref_files_and_storage,listOf(
        SettingsEntry("files","工作区目录",R.string.pref_project_location_access_shizuku_and_root),
        SettingsEntry("code",pythonGroup,R.string.pref_scripts_environment_and_sandbox_storage),
        SettingsEntry("files","环境空间清理"))),
    PreferenceGroup(R.string.pref_permissions_and_security,listOf(
        SettingsEntry("settings","助手权限"),
        SettingsEntry("lock",reviewPage,R.string.pref_approvals_restrictions_and_history))),
    PreferenceGroup(R.string.pref_background_and_automation,listOf(
        SettingsEntry("workflow",taskHistoryPage),
        SettingsEntry("flowClock",backgroundPage,R.string.pref_notifications_overlay_and_battery_limits))),
    PreferenceGroup(R.string.pref_more,listOf(
        SettingsEntry("term","开发环境",R.string.pref_setup_version_control_and_debugging),
        SettingsEntry("info","关于")))
)
private val environmentGroups=listOf(
    PreferenceGroup(R.string.pref_quick_start,listOf(
        SettingsEntry("settings","设置引导",R.string.pref_appearance_models_tools_and_workspace),
        SettingsEntry("tiles",runtimePage,R.string.pref_check_configure_and_maintain_runtimes))),
    PreferenceGroup(R.string.pref_version_control,listOf(SettingsEntry("graph","GitHub"),SettingsEntry("file","Git 身份"))),
    PreferenceGroup(R.string.pref_run_and_debug,listOf(
        SettingsEntry("term","Termux"),
        SettingsEntry("release","工具链下载"),
        SettingsEntry("play","设备增强")))
)

@Composable internal fun SettingsIndex(home:Boolean,back:(()->Unit)?,go:(String)->Unit){
    SettingsPageLayout(if(home)uiString(R.string.pref_settings) else uiString(R.string.pref_developer_tools),back){
        for(group in if(home)mainGroups else environmentGroups){
            SettingsSection(uiString(group.title)){
                group.entries.forEach {entry->SettingsLink(entry.icon,prefLabel(entry.title),if(entry.summary==0)"" else uiString(entry.summary)){go(entry.title)}}
            }
        }
    }
}

@Composable internal fun ExtensionToolSettings(go:(String)->Unit){
    SettingsSection(uiString(R.string.pref_tools_592)){
        SettingsLink("tiles",prefLabel(toolCatalogPage),uiString(R.string.pref_available_tools_and_runtimes)){go(toolCatalogPage)}
        SettingsLink("code",prefLabel(pythonExtensionsPage),uiString(R.string.pref_cpython_libraries_tools_and_modules)){go(pythonExtensionsPage)}
        SettingsLink("term",prefLabel(runtimePackagesPage),uiString(R.string.pref_check_and_install_node_js_rust)){go(runtimePackagesPage)}
        SettingsLink("release",uiString(R.string.pref_toolchain_downloads),uiString(R.string.pref_get_or_update_termux_jadx_and)){go("工具链下载")}
    }
    SettingsSection(uiString(R.string.pref_access_scope)){
        SettingsLink("settings",prefLabel(toolGrantsPage),uiString(R.string.pref_manage_groups_and_tool_permissions)){go(toolGrantsPage)}
        SettingsLink("lock",prefLabel(reviewPage),uiString(R.string.pref_approval_rules_and_history)){go(reviewPage)}
        SettingsLink("book",prefLabel(contextPage),uiString(R.string.pref_tools_skills_and_memory_in_the)){go(contextPage)}
    }
}
