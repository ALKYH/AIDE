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
private val settingsParents=mapOf(reviewOverridesPage to reviewPage,reviewLogPage to reviewPage,pythonExtensionsPage to pythonGroup,"GitHub" to "开发环境","Termux" to "开发环境","设备增强" to "开发环境","Git 身份" to "开发环境","环境空间清理" to "开发环境","工具链下载" to "开发环境","开源组件" to "关于")

@Composable internal fun PrefsPage(settings:SharedPreferences,project:String,page:String,pages:androidx.compose.runtime.saveable.SaveableStateHolder,knowledgeStore:KnowledgeStore,go:(String)->Unit,modelContent:@Composable ()->Unit,
    storage:@Composable ()->Unit,gitHub:@Composable ()->Unit,termux:@Composable ()->Unit,permissions:@Composable ()->Unit,cleanup:@Composable ()->Unit) {
    val parent=settingsParents[page].orEmpty()
    var gestureDestination by remember {mutableStateOf<String?>(null)}
    val back={go(parent)}
    fun depth(route:String)=if(route.isEmpty())0 else if(route in settingsParents)2 else 1
    val progress=rememberBackPreview(page.isNotEmpty(),onGestureCommit={gestureDestination=parent;back()}){gestureDestination=null;back()}
    val previewing by remember {derivedStateOf {progress.floatValue!=0f}}
    CompositionLocalProvider(LocalSettingsUi provides true) {
        Box(Modifier.fillMaxSize()){
            if(previewing)Box(Modifier.fillMaxSize().clearAndSetSemantics {}){
                SettingsContent(settings,project,knowledgeStore,parent,{}, {},{}, {},{}, {},{},{})
            }
            Box(Modifier.fillMaxSize().graphicsLayer {translationX=size.width*progress.floatValue}){
                PanelSwap(page,Modifier.fillMaxSize(),fixedSize=true,direction={from,to->depth(to).compareTo(depth(from))},
                    immediate=page==gestureDestination){shown->
                    pages.SaveableStateProvider(shown){
                        SettingsContent(settings,project,knowledgeStore,shown,{next->gestureDestination=null;go(next)},
                            {gestureDestination=null;go(settingsParents[shown].orEmpty())},modelContent,storage,gitHub,termux,permissions,cleanup)
                    }
                }
            }
        }
    }
}

@Composable private fun SettingsContent(settings:SharedPreferences,project:String,knowledgeStore:KnowledgeStore,page:String,go:(String)->Unit,back:()->Unit,
    modelContent:@Composable ()->Unit,storage:@Composable ()->Unit,gitHub:@Composable ()->Unit,
    termux:@Composable ()->Unit,permissions:@Composable ()->Unit,cleanup:@Composable ()->Unit){
    val ctx=LocalContext.current
    fun link(url:String){ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
    val home=page.isEmpty() || page=="助手"
    if(home || page=="开发环境"){
        SettingsIndex(home,if(home)null else back,go)
        return
    }
    SettingsPageLayout(if(page=="外观")"个性化" else page,back){
        when(page){
            pythonGroup -> PythonSettings(settings,project) { go(pythonExtensionsPage) }
            pythonExtensionsPage -> PythonExtensionsPage(settings,project)
            phonePage -> PhoneSettings(settings,go)
            "助手权限" -> permissions()
            reviewPage,reviewOverridesPage,reviewLogPage -> ToolReviewSettings(settings,page,go)
            "工作区目录" ->storage()
            "设备增强" ->DeviceSettings(settings)
            "模型服务" -> modelContent()
            skillsPage -> SkillSettings(knowledgeStore.skills)
            memoryPage -> MemorySettings(knowledgeStore.memory)
            "GitHub" -> gitHub()
            "Termux" -> termux()
            "语音识别" -> SpeechSettings()
            "对话偏好" -> {
                var alerts by pref(settings,"taskAlerts","开")
                SettingsSection("后台运行"){
                    ToggleRow("任务与确认通知",alerts=="开"){alerts=if(it)"开" else "关"}
                    SettingsLink("settings","系统通知设置","后台完成、失败或需要你确认时提醒，通知中隐藏对话和代码。"){
                        ctx.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,ctx.packageName))
                    }
                    SettingsInfo("长任务","运行中的在线对话使用前台服务。锁屏时如经常中断，请检查系统对 AIDE 和 Termux 的电池限制。")
                }
                var trace by pref(settings,"trace","开")
                SettingsSection("工具调用"){
                    SettingsInfo("连续调用","工具调用不限轮数，可随时停止。长任务可能增加模型用量。")
                    ToggleRow("显示工具记录",trace=="开"){trace=if(it)"开" else "关"}
                }
                val endpoint by pref(settings,"url","")
                val defaultModel by pref(settings,"model","")
                val model by pref(settings,"chatModel",defaultModel)
                if(endpoint.isNotBlank() && model.isNotBlank() && model!=offlineModel)SettingsSection("上下文窗口"){
                    var capacity by pref(settings,windowKey(endpoint,model),"")
                    SettingsInfo(model,"优先使用服务返回的窗口大小。服务未提供时可填写模型容量，留空自动识别。")
                    SettingsForm {
                        Field(capacity,{if(it.isEmpty() || (it.length<=10 && (it.toLongOrNull() ?: 0)>0))capacity=it},
                            "上下文容量（tokens）",keyboardType=androidx.compose.ui.text.input.KeyboardType.Number)
                    }
                }
            }
            "个性化", "外观" -> AppearanceSettings(settings)
            "编辑器" -> {
                var font by pref(settings,"editorFont","14");var numbers by pref(settings,"numbers","开");var indent by pref(settings,"indent","4")
                var inline by pref(settings,"inlineCode","关闭")
                SettingsSection("AI 辅助"){
                    SettingsChoice("行内补全",inlineModes,inline,summary=inlineHelp){inline=it}
                }
                SettingsSection("代码显示"){
                    SettingSlider("字号",font.toIntOrNull() ?: 14,12..20,{"$it sp"}){font=it.toString()}
                    ToggleRow("显示行号",numbers=="开"){numbers=if(it)"开" else "关"}
                }
                SettingsSection("格式"){
                    SettingsChoice("缩进空格数",listOf("2","4","8"),indent){indent=it}
                }
            }
            "Git 身份" -> {
                var author by pref(settings,"author","AIDE");var email by pref(settings,"email","studio@localhost")
                SettingsSection("提交身份"){SettingsForm {Field(author,{author=it},"提交者姓名");Field(email,{email=it},"提交者邮箱",keyboardType=androidx.compose.ui.text.input.KeyboardType.Email)}}
            }
            "环境空间清理" -> {
                cleanup()
                SettingsSection("助手环境"){SettingsLink("code",pythonGroup,"查看虚拟文件占用与清理范围"){go(pythonGroup)}}
            }
            "工具链下载" ->{
                SettingsCard{MenuRow("files","环境空间清理"){go("环境空间清理")}}
                ToolMaintenance {go("Termux")}
            }
            "关于" -> {
                val version=remember {ctx.packageManager.getPackageInfo(ctx.packageName,0)}
                SettingsSection("版本"){SettingsInfo("AIDE",version.versionName+" ("+version.longVersionCode+")")}
                SettingsSection("应用信息"){MenuRow("book","开源组件"){go("开源组件")};MenuRow("info","应用信息"){ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+ctx.packageName)))}}
            }
            "开源组件" ->SettingsSection("组件与许可") {listOf(
                Triple("Miuix","Apache 2.0","https://github.com/compose-miuix-ui/miuix/blob/main/LICENSE"),
                Triple("Jetpack Compose","Apache 2.0","https://github.com/androidx/androidx/blob/androidx-main/LICENSE.txt"),
                Triple("Markwon","Apache 2.0","https://github.com/noties/Markwon"),
                Triple("CPython","PSF","https://github.com/python/cpython"),
                Triple("Chaquopy · Android CPython","MIT","https://github.com/chaquo/chaquopy"),
                Triple("pyfakefs","Apache-2.0","https://github.com/pytest-dev/pyfakefs"),
                Triple("MicroPython","MIT","https://github.com/micropython/micropython"),
                Triple("ulab","MIT","https://github.com/v923z/micropython-ulab"),
                Triple("Vosk Android","Apache 2.0","https://github.com/alphacep/vosk-api/blob/master/COPYING"),
                Triple("Vosk 普通话模型 0.22","Apache 2.0","https://alphacephei.com/vosk/models"),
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
