package com.alky.aide

import android.content.*
import androidx.compose.ui.graphics.graphicsLayer
import android.net.Uri
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable fun pref(store:SharedPreferences,key:String,fallback:String):MutableState<String> {
    val state=remember(store,key){mutableStateOf(store.getString(key,fallback) ?: fallback)}
    DisposableEffect(store,key){
        val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,k-> if(k==key) state.value=store.getString(key,fallback) ?: fallback }
        store.registerOnSharedPreferenceChangeListener(listener)
        onDispose {store.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    return remember(store,key) {object:MutableState<String>{
        override var value:String
            get()=state.value
            set(value){state.value=value;store.edit().putString(key,value).apply()}
        override fun component1()=value
        override fun component2():(String)->Unit = {value=it}
    }}
}
@Composable fun Field(value:String,change:(String)->Unit,title:String,modifier:Modifier=Modifier.fillMaxWidth(),
    keyboardType:androidx.compose.ui.text.input.KeyboardType=androidx.compose.ui.text.input.KeyboardType.Text){
    AideInput(value,change,modifier,label=title,keyboardType=keyboardType)
}
private val settingsParents=mapOf(
    promptPage to contextPage, toolsPage to contextPage, skillsPage to contextPage, memoryPage to contextPage,
    toolGrantsPage to toolsPage,
    reviewOverridesPage to reviewPage,reviewLogPage to reviewPage,pythonExtensionsPage to pythonGroup,
    "GitHub" to "开发环境","Termux" to runtimePage,"设备增强" to "开发环境","Git 身份" to "开发环境",
    "工具链下载" to extensionToolsPage,"开源组件" to "关于", toolCatalogPage to extensionToolsPage,
    runtimePackagesPage to runtimePage, localShellPage to runtimePage, remoteRuntimePage to runtimePage, codexLibraryPage to runtimePage)

@Composable internal fun PrefsPage(settings:SharedPreferences,ws:Workspace,page:String,pages:androidx.compose.runtime.saveable.SaveableStateHolder,knowledgeStore:KnowledgeStore,
    prefix:PrefixInputs,usage:ContextUsage?,slot:String,go:(String)->Unit,modelContent:@Composable ()->Unit,
    storage:@Composable ()->Unit,gitHub:@Composable ()->Unit,termux:@Composable ()->Unit,permissions:@Composable ()->Unit,cleanup:@Composable ()->Unit) {
    // A page can be reached from several groups. Keep the exact path for predictive back,
    // while preserving stable deep links from chat, the workspace and system intents.
    var path by rememberSaveable(ws.projectId){mutableStateOf(arrayListOf<String>())}
    fun route(target:String)=if(path.lastOrNull()==target)path.toList() else
        generateSequence(target){settingsParents[it]}.takeWhile {it.isNotEmpty()}.toList().asReversed()
    val trail=route(page)
    val parent=trail.dropLast(1).lastOrNull().orEmpty()
    var gestureDestination by remember {mutableStateOf<String?>(null)}
    val back={
        path=ArrayList(trail.dropLast(1))
        go(parent)
    }
    fun forward(next:String){
        gestureDestination=null
        path=ArrayList(if(next in trail)trail.take(trail.indexOf(next)+1) else trail+next)
        go(next)
    }
    fun depth(target:String)=route(target).size
    val report = if(page==contextPage || parent==contextPage || page==toolGrantsPage || page==promptPage || page==toolsPage)
        rememberPrefixReport(prefix) else null
    val progress=rememberBackPreview(page.isNotEmpty(),onGestureCommit={gestureDestination=parent;back()}){gestureDestination=null;back()}
    val previewing by remember {derivedStateOf {progress.floatValue!=0f}}
    CompositionLocalProvider(LocalSettingsUi provides true) {
        Box(Modifier.fillMaxSize()){
            if(previewing)Box(Modifier.fillMaxSize().clearAndSetSemantics {}){
                SettingsContent(settings,ws,knowledgeStore,prefix,report,usage,slot,parent,{}, {},{}, {},{}, {},{},{})
            }
            Box(Modifier.fillMaxSize().graphicsLayer {translationX=size.width*progress.floatValue}){
                PanelSwap(page,Modifier.fillMaxSize(),fixedSize=true,direction={from,to->depth(to).compareTo(depth(from))},
                    immediate=page==gestureDestination){shown->
                    pages.SaveableStateProvider(shown){
                        SettingsContent(settings,ws,knowledgeStore,prefix,report,usage,slot,shown,
                            {next->if(shown==page)forward(next)},
                            {if(shown==page){gestureDestination=null;back()}},modelContent,storage,gitHub,termux,permissions,cleanup)
                    }
                }
            }
        }
    }
}

@Composable private fun SettingsContent(settings:SharedPreferences,ws:Workspace,knowledgeStore:KnowledgeStore,
    prefix:PrefixInputs,report:ChatPrefix?,usage:ContextUsage?,slot:String,page:String,go:(String)->Unit,back:()->Unit,
    modelContent:@Composable ()->Unit,storage:@Composable ()->Unit,gitHub:@Composable ()->Unit,
    termux:@Composable ()->Unit,permissions:@Composable ()->Unit,cleanup:@Composable ()->Unit){
    val ctx=LocalContext.current
    val project=ws.projectId
    when(page){
        languagePage->{LanguagePage(back);return}
        toolCatalogPage->{ToolCatalogPage(ws,back);return}
        taskHistoryPage->{TaskHistoryPage(ws,back);return}
    }
    fun link(url:String){ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
    val home=page.isEmpty() || page=="助手"
    if(home || page=="开发环境"){
        SettingsIndex(home,if(home)null else back,go)
        return
    }
    SettingsPageLayout(if(page=="外观")"个性化" else page,back){
        when(page){
            runtimePage -> RuntimeSettings(ws,go)
            extensionToolsPage -> ExtensionToolSettings(go)
            localShellPage -> TermuxInstallation(ctx)
            runtimePackagesPage -> RuntimePackagesSettings(ws,settings,go)
            remoteRuntimePage -> RemoteRuntimeSettings(ws)
            codexLibraryPage -> CodexLibrarySettings(go)
            pythonGroup -> PythonSettings(settings,project) { go(pythonExtensionsPage) }
            pythonExtensionsPage -> PythonExtensionsPage(settings,project)
            phonePage -> PhoneSettings(settings,go)
            "助手权限" -> permissions()
            reviewPage,reviewOverridesPage,reviewLogPage -> ToolReviewSettings(settings,page,go)
            "工作区目录" ->storage()
            "设备增强" ->DeviceSettings(settings)
            "模型服务" -> modelContent()
            contextPage -> ContextSettings(settings,prefix,report,usage,slot,go)
            promptPage -> PromptSettings(settings,report)
            toolsPage -> ContextTools(report,go)
            toolGrantsPage -> ToolGrantSettings(settings)
            skillsPage -> SkillSettings(knowledgeStore.skills)
            memoryPage -> MemorySettings(knowledgeStore.memory)
            "GitHub" -> gitHub()
            "Termux" -> termux()
            "语音识别" -> SpeechSettings()
            backgroundPage -> BackgroundSettings(settings,project){go(backgroundFlowsRoute)}
            "对话偏好" -> {
                var trace by pref(settings,"trace","开")
                SettingsSection(uiString(R.string.pref_tool_calls)){
                    SettingsInfo(uiString(R.string.pref_consecutive_calls),uiString(R.string.pref_no_fixed_call_limit_stop_anytime))
                    ToggleRow(uiString(R.string.pref_show_tool_history),trace=="开"){trace=if(it)"开" else "关"}
                }
            }
            "个性化", "外观" -> AppearanceSettings(settings)
            "编辑器" -> EditorSettings(settings)
            "Git 身份" -> {
                var author by pref(settings,"author","AIDE");var email by pref(settings,"email","studio@localhost")
                SettingsSection(uiString(R.string.pref_commit_identity)){SettingsForm {Field(author,{author=it},uiString(R.string.pref_author_name));Field(email,{email=it},uiString(R.string.pref_author_email),keyboardType=androidx.compose.ui.text.input.KeyboardType.Email)}}
            }
            "环境空间清理" -> {
                cleanup()
                SettingsSection(uiString(R.string.pref_assistant_environment)){SettingsLink("code",prefLabel(pythonGroup),uiString(R.string.pref_view_virtual_file_size_and_cleanup)){go(pythonGroup)}}
            }
            "工具链下载" ->{
                SettingsCard{MenuRow("files",uiString(R.string.pref_storage_cleanup)){go("环境空间清理")}}
                ToolMaintenance {go("Termux")}
            }
            "关于" -> {
                val version=remember {ctx.packageManager.getPackageInfo(ctx.packageName,0)}
                SettingsSection(uiString(R.string.pref_version)){SettingsInfo("AIDE",version.versionName+" ("+version.longVersionCode+")")}
                SettingsSection(uiString(R.string.pref_app_info)){MenuRow("book",uiString(R.string.pref_open_source)){go("开源组件")};MenuRow("info",uiString(R.string.pref_app_info)){ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+ctx.packageName)))}}
            }
            "开源组件" ->SettingsSection(uiString(R.string.pref_components_and_licenses)) {listOf(
                Triple("Miuix","Apache 2.0","https://github.com/compose-miuix-ui/miuix/blob/main/LICENSE"),
                Triple("Jetpack Compose","Apache 2.0","https://github.com/androidx/androidx/blob/androidx-main/LICENSE.txt"),
                Triple("Markwon","Apache 2.0","https://github.com/noties/Markwon"),
                Triple("CPython","PSF","https://github.com/python/cpython"),
                Triple("Chaquopy · Android CPython","MIT","https://github.com/chaquo/chaquopy"),
                Triple("pyfakefs","Apache-2.0","https://github.com/pytest-dev/pyfakefs"),
                Triple("MicroPython","MIT","https://github.com/micropython/micropython"),
                Triple("ulab","MIT","https://github.com/v923z/micropython-ulab"),
                Triple("Vosk Android","Apache 2.0","https://github.com/alphacep/vosk-api/blob/master/COPYING"),
                Triple(uiString(R.string.pref_vosk_mandarin_0_22),"Apache 2.0","https://alphacephei.com/vosk/models"),
                Triple("JNA","Apache 2.0 / LGPL 2.1+","https://github.com/java-native-access/jna/blob/master/LICENSE"),
                Triple("JGit","EDL 1.0","https://github.com/eclipse-jgit/jgit/blob/master/LICENSE"),
                Triple("JADX","Apache 2.0","https://github.com/skylot/jadx/blob/master/LICENSE"),
                Triple("Apktool","Apache 2.0","https://apktool.org"),
                Triple("baksmali","BSD","https://github.com/google/smali"),
                Triple("Shizuku API","MIT","https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE"),
                Triple("Termux","GPL 3.0","https://github.com/termux/termux-app/blob/master/LICENSE.md"),
                Triple("Gradle","Apache 2.0","https://github.com/gradle/gradle/blob/master/LICENSE"),
                Triple("Janino","BSD 3-Clause","https://github.com/janino-compiler/janino/blob/master/LICENSE"),
                Triple("Android apksig","Apache 2.0","https://android.googlesource.com/platform/tools/apksig/"),
                Triple("Dalvik DX","Apache 2.0","https://github.com/JakeWharton/dalvik-dx")
            ).forEach {(n,l,u)->MenuRow("book",n,l){link(u)}}}
        }
    }
}

@Composable internal fun EditorSettings(settings: SharedPreferences) {
    var font by pref(settings,"editorFont","14");var numbers by pref(settings,"numbers","开");var indent by pref(settings,"indent","4")
    var inline by pref(settings,"inlineCode","关闭")
    SettingsSection(uiString(R.string.pref_ai_assistance)){
        SettingsChoice(uiString(R.string.pref_inline_completion),inlineModes,inline,summary=uiString(R.string.pref_sends_the_filename_and_nearby_code),optionLabel=::prefLabel){inline=it}
    }
    SettingsSection(uiString(R.string.pref_code_display)){
        SettingSlider(uiString(R.string.pref_font_size),font.toIntOrNull() ?: 14,12..20,{"$it sp"}){font=it.toString()}
        ToggleRow(uiString(R.string.pref_line_numbers),numbers=="开"){numbers=if(it)"开" else "关"}
    }
    SettingsSection(uiString(R.string.pref_formatting)){
        SettingsChoice(uiString(R.string.pref_indent_width),listOf("2","4","8"),indent){indent=it}
    }
}
