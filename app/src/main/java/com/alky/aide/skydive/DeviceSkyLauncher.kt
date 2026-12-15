package com.alky.aide

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.Manifest
import android.speech.SpeechRecognizer
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

internal const val skyLocalEndpoint="http://127.0.0.1:19879/v1"
internal data class SkyTarget(val label:String,val pkg:String,val uid:Int)
internal data class SkyLaunch(val target:SkyTarget?,val voice:Boolean,val task:String,val model:String,val endpoint:String,
    val key:String,val readOnly:Boolean,val root:Boolean,val engine:ModelEngine)

private fun Context.homePackage()=packageManager.resolveActivity(
    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName

private fun Context.skyTarget(info:ApplicationInfo,home:String?):SkyTarget? {
    val pkg=info.packageName
    if(!info.enabled || pkg==home || !SkyDeviceRules.candidate(pkg,info.uid,applicationInfo.uid))return null
    return SkyTarget(info.loadLabel(packageManager).toString().take(40),pkg,info.uid)
}

internal fun Context.skyTarget(pkg:String):SkyTarget? {
    if(pkg==packageName)return null
    val info=try {packageManager.getApplicationInfo(pkg,0)}
        catch(_:android.content.pm.PackageManager.NameNotFoundException){return null}
    return skyTarget(info,homePackage())
}

internal fun Context.skyTargets():List<SkyTarget> {
    val launcher=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val home=homePackage()
    return packageManager.queryIntentActivities(launcher,0).mapNotNull {info->
        skyTarget(info.activityInfo.applicationInfo,home)
    }.distinctBy {it.pkg}.sortedBy {it.label}
}

@Composable internal fun DeviceSkyLauncher(task:String?,settings:SharedPreferences,mode:DeviceMode,engine:ModelEngine,
    model:String,endpoint:String,key:()->String,dismiss:()->Unit,started:()->Unit,
    configure:(String,String)->Unit){
    if(task==null)return
    val context=LocalContext.current
    val debug=context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0
    var targets by remember {mutableStateOf(emptyList<SkyTarget>())}
    var selected by remember {mutableStateOf<SkyTarget?>(null)}
    var follow by remember {mutableStateOf(true)}
    val canSpeak=remember {runCatching {
        (Build.VERSION.SDK_INT>=31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) ||
            SpeechRecognizer.isRecognitionAvailable(context)
    }.getOrDefault(false)}
    var voice by remember {mutableStateOf(canSpeak && hasMicrophonePermission(context))}
    var voiceNote by remember {mutableStateOf("")}
    val microphone=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        voice=granted
        voiceNote=if(granted)"" else "请在系统设置中允许麦克风，仍可使用文字任务"
    }
    var picking by remember {mutableStateOf(false)}
    var search by remember {mutableStateOf("")}
    var request by remember(task){mutableStateOf(task)}
    var local by remember {mutableStateOf(false)}
    var broker by remember {mutableStateOf("")}
    var ready by remember {mutableStateOf(false)}
    var overlay by remember {mutableStateOf(false)}
    var failure by remember {mutableStateOf("")}
    var pending by remember {mutableStateOf<SkyLaunch?>(null)}
    var readOnly by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val configured=model.isNotBlank() && model!=offlineModel && endpoint.isNotBlank()
    val provider=if(local)"本机测试 · 127.0.0.1" else if(configured)model+" · "+endpoint.toUri().host.orEmpty() else "未选择模型"
    val protocol=if(engine==ModelEngine.Codex)"Responses" else "Chat Completions"
    var testing by remember {mutableStateOf(false)}
    var probe by remember(model,endpoint,engine){mutableStateOf("")}
    fun leave(page:String)=configure(request,page)
    fun close(){if(picking)picking=false else if(pending==null)dismiss()}
    LaunchedEffect(picking){
        if(picking)targets=withContext(Dispatchers.IO){context.skyTargets()}
    }
    LaunchedEffect(Unit) {
        while(true){
            broker=DeviceAccess.brokerStatus()
            ready=runCatching {DeviceAccess.brokerReady() && (mode!=DeviceMode.ROOT || Shizuku.getUid()==0)}.getOrDefault(false)
            overlay=Settings.canDrawOverlays(context)
            delay(750)
        }
    }
    val capture=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val config=pending
        pending=null
        val data=result.data
        if(config!=null && result.resultCode==Activity.RESULT_OK && data!=null){
            runCatching {
                SkyDeviceService.start(context,config,data)
                started()
                dismiss()
            }.onFailure {failure=it.message ?: "无法启动设备操作"}
        }else failure="未共享屏幕，任务尚未开始"
    }
    val canStart=(local || configured) && (follow || selected!=null) &&
        ready && overlay && !testing && pending==null
    val hint=when {
        !configured && !local -> "配置支持图片和工具调用的模型"
        !ready && mode==DeviceMode.ROOT -> "需要以 Root 启动的 Shizuku 或 Sui"
        else -> ""
    }
    WorkspaceDialog(::close,if(picking)"选择目标应用" else "手机操作",text={
        if(picking){
            Column {
                AideInput(search,{search=it},hint="搜索应用名称或包名",clearable=true)
                val matches=targets.filter {it.label.contains(search.trim(),true) || it.pkg.contains(search.trim(),true)}
                Column(Modifier.heightIn(max=340.dp).verticalScroll(rememberScrollState())){
                    if(matches.isEmpty())Text("未找到匹配的应用")
                    matches.forEach {app->SettingsAction(app.label,app.pkg){
                        follow=false
                        selected=app
                        failure=""
                        picking=false
                    }}
                }
            }
        }else Column(Modifier.verticalScroll(rememberScrollState())){
            SpeechInput(request,{request=it},Modifier.fillMaxWidth(),label="本次任务",limit=1200,owner=task,
                active=pending==null)
            SettingsSwitch("跟随前台应用",follow,summary=if(follow)"任务执行时自动跟随，切换应用也会共享画面" else "仅操作指定应用的当前窗口"){follow=it}
            if(!follow)SettingsAction("目标应用",selected?.let {it.label+" · "+it.pkg} ?: "点此选择应用"){
                search=""
                picking=true
            }
            SettingsSwitch("悬浮窗语音",voice,canSpeak,summary=when{
                !canSpeak -> "系统语音服务不可用，仍可使用悬浮窗打字"
                voiceNote.isNotEmpty() -> voiceNote
                voice -> "点语音中断当前任务，说完自动执行"
                else -> "关闭语音也能直接在悬浮窗打字"
            }){on->
                if(!on || hasMicrophonePermission(context))voice=on
                else microphone.launch(Manifest.permission.RECORD_AUDIO)
            }
            if(!local && configured){
                SettingsAction(if(testing)"正在验证 API…" else "测试 API · $protocol",
                    provider+"\n"+probe.ifBlank {"仅发送测试图片，验证工具调用和图片回传"},!testing){
                    testing=true
                    probe=""
                    scope.launch {
                        try {
                            checkSkyApi(context,engine,endpoint,model,key())
                            probe="已通过工具调用与图片读数测试"
                        }catch(e:TimeoutCancellationException){probe="测试超时，请检查模型服务"}
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){probe=skyFailure(e,"API 验证失败")}
                        finally {testing=false}
                    }
                }
            }else if(!local)SettingsAction("配置模型服务",hint){leave("模型服务")}
            SettingsSwitch("只观察",readOnly,summary=if(readOnly)"只读取画面，不执行输入"
                else "自动执行点击、滑动、输入和返回，不逐步询问"){readOnly=it}
            if(!ready)SettingsAction("授权 Shizuku",broker){
                runCatching {Shizuku.requestPermission(4271)}.onFailure {failure="请先启动 Shizuku"}
            }
            if(!overlay)SettingsAction("允许悬浮窗","显示指令、光标和停止按钮"){
                runCatching {context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,("package:"+context.packageName).toUri()))}
                    .onFailure {failure="请在系统设置里允许 AIDE 显示在其他应用上层"}
            }
            if(debug && !configured)SettingsSwitch("本地 Qwen 测试",local,summary="调试用 · 127.0.0.1:19879 · 不发送密钥"){local=it}
            if(ready && overlay)Text("Shizuku "+broker+" · 悬浮窗就绪",style=MaterialTheme.typography.bodySmall)
            if(local || configured)Text("执行时将当前应用的画面与控件文字发送给 $provider。请隐藏通知，避开敏感页面。可随时停止。",style=MaterialTheme.typography.bodySmall)
            if(failure.isNotBlank())Text(failure,color=MaterialTheme.colorScheme.error)
            else if(hint.isNotEmpty() && (configured || local))Text(hint)
        }
    },confirmButton={
        if(!picking)WorkbenchButton(onClick={
            runCatching {
                failure=""
                val target=if(follow)null else requireNotNull(selected)
                val token=if(local)"" else key()
                if(!local)skyServiceUrl(engine,endpoint)
                check(settings.getString("deviceMode",DeviceMode.STANDARD.name)==mode.name){"设备模式已改变，请重试"}
                check(!voice || hasMicrophonePermission(context)){"请重新授权麦克风或关闭悬浮窗语音"}
                pending=SkyLaunch(target,voice,request.trim(),if(local)"Qwen3.5-0.8B" else model,
                    if(local)skyLocalEndpoint else endpoint,token,readOnly,mode==DeviceMode.ROOT,if(local)ModelEngine.Codex else engine)
                val manager=context.getSystemService(MediaProjectionManager::class.java)
                capture.launch(if(Build.VERSION.SDK_INT>=34)manager.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent())
            }.onFailure {pending=null;failure=it.message ?: "无法申请屏幕共享"}
        },enabled=canStart){Text(if(request.isBlank())"启动悬浮窗" else if(readOnly)"共享并观察" else "共享并自动执行")}
    },dismissButton={WorkbenchButton(::close){Text(if(picking)"返回" else "取消")}})
}
