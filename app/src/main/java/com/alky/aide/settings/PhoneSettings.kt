package com.alky.aide

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import android.Manifest
import android.os.Build
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONObject
import rikka.shizuku.Shizuku

private val screenOptions=listOf(RailOption("主屏","device"),RailOption("虚拟屏","tiles"))

internal fun phoneOverlayAllowed(context:Context)=runCatching {Settings.canDrawOverlays(context)}.getOrDefault(false)

internal fun openPhoneOverlaySettings(context:Context,launch:(Intent)->Unit):Boolean =
    listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,("package:"+context.packageName).toUri()),
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)).any {runCatching {launch(it)}.isSuccess}

@Composable internal fun PhoneSettings(settings:SharedPreferences,go:(String)->Unit,start:(()->Unit)?=null){
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val mode by pref(settings,"phone.access",phoneOff)
    val groups by pref(settings,"toolGroups",toolGroups.keys.joinToString(","))
    val denied by pref(settings,"agentDeniedTools","")
    val access=remember(mode,groups,denied){settings.phoneAccess()}
    var screen by pref(settings,phoneDisplayKey,"主屏")
    val virtual=screen=="虚拟屏"
    var canvasClick by pref(settings,"phone.canvasClick","off")
    var windowVision by pref(settings,"phone.windowVision","off")
    var share by pref(settings,"phone.share","off")
    var channel by pref(settings,"phone.channel","自动")
    var voice by pref(settings,"phone.voice","off")
    var interrupt by pref(settings,"phone.barge","off")
    var overlay by remember {mutableStateOf(false)}
    var broker by remember {mutableStateOf(false)}
    var rootBroker by remember {mutableStateOf(false)}
    var accessReady by remember {mutableStateOf(false)}
    var microphone by remember {mutableStateOf(false)}
    var note by remember {mutableStateOf("")}
    var advanced by rememberSaveable {mutableStateOf(false)}
    val address by pref(settings,"url","")
    val defaultModel by pref(settings,"model","")
    val model by pref(settings,"chatModel",defaultModel.ifBlank {offlineModel})
    val engine by pref(settings,"modelEngine",ModelEngine.Native.name)
    val provider=chatDigest("$engine:$address")
    val configured=address.isNotBlank() && model!=offlineModel && model.isNotBlank()
    var realtime by pref(settings,"phone.realtime.$provider","off")
    var liveModel by pref(settings,"phone.liveModel.$provider","gpt-realtime-2.1")
    val service=if(configured)(if(realtime=="on")liveModel else model)+" · "+address.toUri().host.orEmpty() else "本机快捷操作"
    fun refresh(){
        overlay=phoneOverlayAllowed(context)
        microphone=hasMicrophonePermission(context)
        accessReady=SkyAccessibility.connected!=null
        broker=runCatching {DeviceAccess.brokerReady()}.getOrDefault(false)
        rootBroker=broker && DeviceAccess.rootBroker()
    }
    DisposableEffect(lifecycle){
        val resume=LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_RESUME)refresh()}
        val received=Shizuku.OnBinderReceivedListener {refresh()}
        val died=Shizuku.OnBinderDeadListener {refresh()}
        val grant=Shizuku.OnRequestPermissionResultListener {code,result->
            if(code==4271){refresh();note=if(result==0)"" else "请在 Shizuku 中允许 AIDE"}
        }
        lifecycle.addObserver(resume)
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(died)
        Shizuku.addRequestPermissionResultListener(grant)
        refresh()
        onDispose {
            lifecycle.removeObserver(resume)
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(died)
            Shizuku.removeRequestPermissionResultListener(grant)
        }
    }
    val mic=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        microphone=it
        voice=if(it)"on" else "off"
        note=if(it)"" else "未允许麦克风，仍可使用键盘"
    }
    val active=phoneChannel(channel,broker,accessReady)
    val ready=access!=phoneOff && active!=null && overlay
    val canUseVirtual=Build.VERSION.SDK_INT>=34
    val usesImage=(!virtual && share=="on") ||
        (canUseVirtual && windowVision=="on" && (virtual || active=="无障碍"))
    fun system(intent:Intent){
        note=""
        runCatching {context.startActivity(intent)}.onFailure {note="请在系统设置中手动授权"}
    }
    SettingsSection("操作屏幕"){
        if(canUseVirtual)SettingsForm {
            OptionRail(screenOptions,screen){screen=it;note=""}
            PanelSwap(virtual){side->
                Text(if(side)"在独立屏幕上运行，尽量不打扰主屏。应用数据和账号仍然共享。锁屏或任务冲突时暂停。"
                    else "在当前屏幕上操作，可通过悬浮窗随时查看或停止。",
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }else if(virtual)SettingsAction("切回主屏","当前系统不支持虚拟屏，需要 Android 14 或更高版本。"){screen="主屏"}
        else SettingsInfo("主屏","虚拟屏需要 Android 14 或更高版本。","device")
    }
    SettingsSection("手机操作"){
        SettingsChoice("访问权限",listOf(phoneOff,phoneWatch,phoneControl),access,
            if(virtual)"虚拟屏需要选择「允许操作」。模型会收到副屏控件文字和位置。"
            else "模型任务会发送控件文字和位置。\n允许操作后可自动跨应用操作。"){value->
            settings.setPhoneAccess(value)
            note=""
        }
        SettingsLink("model","模型服务",service){go("模型服务")}
        PanelExpansion(!virtual){Column {
            var notePackage by pref(settings,NoteTargets.preference,"")
            val editors by produceState<List<SkyTarget>>(emptyList(),context){
                value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){NoteTargets.apps(context,true)}
            }
            val names=listOf("自动识别")+editors.map {it.label}
            SettingsChoice("图文笔记应用",names,names[editors.indexOfFirst {it.pkg==notePackage}+1],
                "使用系统浏览器和已安装的笔记应用，需要无障碍和悬浮窗。可在目标里指定笔记应用。"){
                notePackage=editors.getOrNull(names.indexOf(it)-1)?.pkg.orEmpty()
            }
            SettingsInfo("网页资料与笔记","搜索关键词会发给搜索引擎，公开网页摘录交给当前模型。操作会覆盖剪贴板，图片经系统分享交给笔记应用，保存位置和同步由该应用决定。说“生成 AIDE 笔记”可仅在应用内整理。")
        }}
    }
    SettingsSection("设备授权"){
        val channels=if(virtual && channel!="无障碍")listOf("自动","Shizuku","Root")
            else listOf("自动","Shizuku","无障碍","Root")
        SettingsChoice("操作通道",channels,channel,
            if(virtual)when {
                channel=="无障碍"->"无障碍无法单独创建虚拟屏，请改选自动、Shizuku 或 Root。"
                channel=="Root"->"使用 Root 通道。首次运行可能需要在 Root 管理器中授权。"
                rootBroker->"当前 Shizuku 以 Root 运行，请手动改选 Root。"
                broker->DeviceAccess.brokerStatus()
                else->"需要 Shizuku 或 Root。自动模式不会主动申请 Root。"
            }else when(active){
                "Root"->"优先使用 Root Shizuku / Sui。仅用 su 时速度较慢，需管理器授权"
                "Shizuku"->"Shizuku / Sui 已就绪"
                "无障碍"->"无障碍已就绪"
                else->"选择一种通道即可，自动优先使用 Shizuku"
            }){channel=it;note=""}
        val needsBroker=if(virtual)channel in listOf("自动","Shizuku") ||
            channel=="Root" && runCatching {Shizuku.pingBinder()}.getOrDefault(false) else channel!="无障碍" && active==null
        if(needsBroker && !broker)SettingsAction("授权 Shizuku",DeviceAccess.brokerStatus()){
            note=""
            runCatching {
                if(!Shizuku.pingBinder())system(context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    ?: error("请先启动 Shizuku 或 Sui"))
                else Shizuku.requestPermission(4271)
            }.onFailure {note="请先启动 Shizuku 或 Sui，并授权 AIDE"}
        }
        if(virtual || (channel!="Shizuku" && active==null))SettingsLink("device",
            if(accessReady)"无障碍服务" else "开启无障碍",
            if(virtual){
                if(accessReady)"已连接 · 用于读取和操作副屏控件" else "虚拟屏还需要开启 AIDE 无障碍服务"
            }else "通过系统无障碍服务操作控件"){
            system(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        SettingsLink("tiles",if(virtual)"虚拟屏悬浮窗" else "悬浮窗",if(virtual){
            if(overlay)"已允许 · 仅从工具卡片手动打开" else "可选授权 · 在其他应用上方预览和接管虚拟屏"
        }else if(overlay)"已允许" else "允许在其他应用上层显示"){
            note=if(openPhoneOverlaySettings(context,context::startActivity))"" else "请在系统设置中允许 AIDE 显示悬浮窗"
        }
        if(note.isNotEmpty())SettingsInfo("授权提示",note)
    }
    SettingsSection("会话"){
        PanelExpansion(!virtual){Column {
            SettingsSwitch("悬浮窗语音",voice=="on" && microphone,summary="点按麦克风听写指令"){on->
                if(!on){voice="off";interrupt="off"}
                else if(hasMicrophonePermission(context)){microphone=true;voice="on"}
                else mic.launch(Manifest.permission.RECORD_AUDIO)
            }
            if(voice=="on" && microphone){
                if(SpeechOptions(context).preferred==SpeechEngine.Vosk)
                    SettingsSwitch("说话打断",interrupt=="on",summary="执行时使用本机麦克风监听"){interrupt=if(it)"on" else "off"}
                else SettingsLink("mic","语音识别","使用本地 Vosk 可开启说话打断"){go("语音识别")}
            }
        }}
        if(canUseVirtual && (virtual || ((active=="无障碍" || channel=="无障碍") && share!="on"))){
            SettingsSwitch("窗口视觉兜底",windowVision=="on",summary="控件不足时，将当前应用的窗口截图发给模型。遮挡输入框和键盘，画布内容仍可见。无控件点击默认逐次确认。"){
                windowVision=if(it)"on" else "off"
                if(!it)canvasClick="off"
            }
            if(windowVision=="on")SettingsSwitch("自动标记画布",canvasClick=="on",summary="仅按明确指令在绘图工具中给唯一可识别的空心图形中心点一次。会修改画布，其他无控件点击仍需确认。"){
                canvasClick=if(it)"on" else "off"
            }
        }
        if(!virtual)SettingsSwitch("共享屏幕画面",share=="on",summary=if(share=="on")"每次会话由系统确认，模型可接收截图" else "默认读取控件。开启后使用系统屏幕共享"){on->
            share=if(on)"on" else "off"
        }
        SettingsAction(if(advanced)"收起执行偏好" else "执行偏好",if(configured)"多步规划、快捷点击和实时连接" else "多步规划与快捷点击"){advanced=!advanced}
        PanelExpansion(advanced){Column {
            var plans by pref(settings,"phone.plan","on")
            var quick by pref(settings,"phone.quick","on")
            SettingsSwitch("多步规划",plans=="on",summary="边规划边执行，自动核验搜索、列表滚动和标签切换"){plans=if(it)"on" else "off"}
            SettingsSwitch("本地快捷点击",quick=="on"){quick=if(it)"on" else "off"}
            if(configured){
                val capabilities by pref(settings,"modelCapabilities."+chatDigest(address),"{}")
                val low=remember(capabilities,model){runCatching {
                    val levels=JSONObject(capabilities).optJSONArray(model)
                    levels!=null && (0 until levels.length()).any {levels.optString(it)=="low"}
                }.getOrDefault(false)}
                var speed by pref(settings,"phone.low."+chatDigest("$engine:$address:$model"),"off")
                if(low && realtime!="on"){
                    SettingsSwitch("优先响应速度",speed=="on"){speed=if(it)"on" else "off"}
                }
                SettingsSwitch("实时视觉连接",realtime=="on",summary="不可用时自动改用当前对话模型"){realtime=if(it)"on" else "off"}
                if(realtime=="on")SettingsForm {Field(liveModel,{liveModel=it.take(128)},"实时模型 ID")}
                key(provider,model,liveModel,realtime,speed,virtual,usesImage){
                    val host=LocalActivity.current as ComponentActivity
                    val scope=rememberCoroutineScope()
                    var testing by remember {mutableStateOf(false)}
                    var result by remember {mutableStateOf("")}
                    SettingsAction(if(testing)"正在验证…" else "测试模型连接",result.ifBlank {if(usesImage)"使用测试图验证读图和工具调用" else "使用模拟控件验证工具调用，不发送截图"},!testing){
                        testing=true
                        scope.launch {
                            try {
                                val token=ViewModelProvider(host)[ModelSession::class.java].key(context,address)
                                result=checkSkyApi(context,ModelEngine.valueOf(engine),address,model,token,
                                    low && speed=="on",liveModel.trim().takeIf {realtime=="on"},!usesImage)
                            }catch(e:TimeoutCancellationException){result="验证超时"}
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){result=skyFailure(e,"连接失败")}
                            finally {testing=false}
                        }
                    }
                }
            }
        }}
        if(virtual)SettingsInfo("查看与接管","默认在后台运行，无需共享主屏。展开工具卡片可预览、接管或停止。也可打开悬浮窗，点按放大后操作。","chat")
        else {
            SettingsInfo("停止操作","长按浮标或点击通知中的停止。空闲 4 分钟自动结束。")
            if(start!=null)SettingsAction("启动悬浮窗",enabled=ready,click=start)
        }
    }
}
