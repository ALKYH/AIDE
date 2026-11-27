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
@Composable fun PrefsPage(settings:SharedPreferences,page:String,go:(String)->Unit,modelContent:@Composable ()->Unit,
    storage:@Composable ()->Unit,gitHub:@Composable ()->Unit,termux:@Composable ()->Unit,permissions:@Composable ()->Unit,cleanup:@Composable ()->Unit) {
    val parents=mapOf("GitHub" to "开发环境","Termux" to "开发环境","设备增强" to "开发环境","Git 身份" to "开发环境","环境空间清理" to "开发环境","工具链下载" to "开发环境","开源组件" to "关于")
    val parent=parents[page].orEmpty()
    var gestureDestination by remember {mutableStateOf<String?>(null)}
    val back={go(parent)}
    fun depth(route:String)=if(route.isEmpty())0 else if(route in parents)2 else 1
    val progress=rememberBackPreview(page.isNotEmpty(),onGestureCommit={gestureDestination=parent;back()}){gestureDestination=null;back()}
    val previewing by remember {derivedStateOf {progress.floatValue!=0f}}
    val pages=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    CompositionLocalProvider(LocalSettingsUi provides true) {
        Box(Modifier.fillMaxSize()){
            if(previewing)Box(Modifier.fillMaxSize().clearAndSetSemantics {}){
                SettingsContent(settings,parent,{}, {},{}, {},{}, {},{},{})
            }
            Box(Modifier.fillMaxSize().graphicsLayer {translationX=size.width*progress.floatValue}){
                PanelSwap(page,Modifier.fillMaxSize(),direction={from,to->depth(to).compareTo(depth(from))},
                    immediate=page==gestureDestination){shown->
                    pages.SaveableStateProvider(shown){
                        SettingsContent(settings,shown,{next->gestureDestination=null;go(next)},
                            {gestureDestination=null;go(parents[shown].orEmpty())},modelContent,storage,gitHub,termux,permissions,cleanup)
                    }
                }
            }
        }
    }
}

@Composable private fun SettingsContent(settings:SharedPreferences,page:String,go:(String)->Unit,back:()->Unit,
    modelContent:@Composable ()->Unit,storage:@Composable ()->Unit,gitHub:@Composable ()->Unit,
    termux:@Composable ()->Unit,permissions:@Composable ()->Unit,cleanup:@Composable ()->Unit){
    val ctx=LocalContext.current
    fun link(url:String){ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
    val home=page.isEmpty() || page=="助手"
    SettingsPageLayout(if(home)"设置" else if(page=="外观")"个性化" else page,if(home)null else back){
        when(page){
            "", "助手" -> {
                SettingsCard{SettingsLink("tiles","开发环境","工具链、构建与安装"){go("开发环境")}}
                SettingsSection("工作区"){
                    SettingsLink("code","编辑器"){go("编辑器")}
                    SettingsLink("files","工作区目录"){go("工作区目录")}
                }
                SettingsSection("助手"){
                    SettingsLink("model","模型服务"){go("模型服务")}
                    SettingsLink("settings","助手权限"){go("助手权限")}
                    SettingsLink("chat","对话偏好"){go("对话偏好")}
                }
                SettingsSection("应用"){
                    SettingsLink("sun","个性化"){go("个性化")}
                    SettingsLink("info","关于"){go("关于")}
                }
            }
            "助手权限" -> permissions()
            "开发环境" -> {
                SettingsCard{SettingsLink("settings","设置引导","检查权限和手机构建环境"){go("设置引导")}}
                SettingsSection("构建与分析"){
                    SettingsLink("term","Termux"){go("Termux")}
                    SettingsLink("release","工具链下载"){go("工具链下载")}
                    SettingsLink("files","环境空间清理"){go("环境空间清理")}
                }
                SettingsSection("连接仓库"){
                    SettingsLink("graph","GitHub"){go("GitHub")}
                    SettingsLink("file","Git 身份"){go("Git 身份")}
                }
                SettingsSection("安装与调试"){SettingsLink("play","设备增强"){go("设备增强")}}
            }
            "工作区目录" ->storage()
            "设备增强" ->DeviceSettings(settings)
            "模型服务" -> modelContent()
            "GitHub" -> gitHub()
            "Termux" -> termux()
            "对话偏好" -> {
                var trace by pref(settings,"trace","开");var steps by pref(settings,"steps","16")
                SettingsSection("工具调用"){
                    SettingSlider("每轮最大工具步数",steps.toIntOrNull() ?: 16,1..32){steps=it.toString()}
                    ToggleRow("显示工具记录",trace=="开"){trace=if(it)"开" else "关"}
                }
            }
            "个性化", "外观" -> AppearanceSettings(settings)
            "编辑器" -> {
                var font by pref(settings,"editorFont","14");var numbers by pref(settings,"numbers","开");var indent by pref(settings,"indent","4")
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
            "环境空间清理" ->cleanup()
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
