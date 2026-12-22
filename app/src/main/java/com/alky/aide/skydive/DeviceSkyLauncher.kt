package com.alky.aide

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.Manifest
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

internal const val skyLocalEndpoint="http://127.0.0.1:19879/v1"
internal data class SkyTarget(val label:String,val pkg:String,val uid:Int){
    // Localized search metadata must not change the identity used for UID checks.
    var aliases:List<String> = emptyList()
        private set
    fun localized(names:List<String>)=apply {aliases=names}
}
internal data class SkyLaunch(val target:SkyTarget?,val voice:Boolean,val task:String,val model:String,val endpoint:String,
    val key:String,val readOnly:Boolean,val root:Boolean,val engine:ModelEngine,
    val initial:SkyTarget?=target,val handoff:PhoneHandoff?=null,val lowEffort:Boolean=false,
    val realtime:Boolean=false,val quickTap:Boolean=true,val bargeIn:Boolean=false,
    val accessibility:Boolean=false,val binding:SkyBinding?=null,val chatLoop:Boolean=false,val chatApps:List<SkyTarget> = emptyList(),val plans:Boolean=false,val streamPlans:Boolean=true,
    val clientFactory:(()->TurnEngine)?=null,
    val speechSource:suspend (Context,()->Unit,()->Unit,(String)->Unit)->String={ctx,ready,onset,partial->
        OfflineDictation {kotlinx.coroutines.withContext(Dispatchers.Main.immediate){onset()}}.listen(ctx,ready,partial)
    })

internal class PhoneHandoff(val firstApp:String){
    val result=CompletableDeferred<String>()
    val progress=kotlinx.coroutines.flow.MutableStateFlow("")
    var started=false
}

internal fun List<SkyTarget>.resolveApp(query:String):SkyTarget? {
    val name=query.trim()
    if(name.isBlank())return null
    return singleOrNull {it.pkg==name} ?: singleOrNull {it.label.equals(name,true)}
        ?: singleOrNull {it.aliases.any {alias->alias.equals(name,true)}}
}

internal fun skyLaunchName(task:String):String? {
    val name=Regex("""(?:(?:请你|请|帮我|替我|麻烦你|麻烦|直接|再|接着|然后|please\s+)\s*)*(?:打开|进入|启动|切换到|切到|回到|转到|open\s+|launch\s+|switch to\s+)\s*[「“"]?([^，。！？,!?；;\n]{1,120})""",RegexOption.IGNORE_CASE)
        .matchEntire(task.trim().trimEnd('。','！','!'))?.groupValues?.get(1) ?: return null
    return name.trim().trimEnd('」','”','"').ifBlank {null}
}

// Read translations supplied by the installed app, without loading its code.
private fun Context.localizedLabels(info:ApplicationInfo):List<String> {
    if(info.labelRes==0)return emptyList()
    val other=runCatching {createPackageContext(info.packageName,0)}.getOrNull() ?: return emptyList()
    return listOf(java.util.Locale.SIMPLIFIED_CHINESE,java.util.Locale.ENGLISH).mapNotNull {locale->
        runCatching {
            val config=android.content.res.Configuration().apply {setLocale(locale)}
            other.createConfigurationContext(config).getString(info.labelRes).trim().take(40)
        }.getOrNull()?.takeIf {it.isNotBlank()}
    }.distinct()
}
private val appVerb=Regex("""(?:打开|进入|启动|切换到|切到|回到|转到|使用|在|用|去|\bopen\b|\blaunch\b|\bswitch to\b|\bin\b)\s*[「“"]?""",RegexOption.IGNORE_CASE)
private val directIntent=Regex("""^(?:(?:请你|请|帮我|替我|麻烦你|麻烦|直接|先|再|接着|然后|在手机上|用手机|please\s+)\s*)*(?:打开|进入|启动|切换到|切到|回到|转到|使用|在|用|去|open\s+|launch\s+|switch to\s+)""",RegexOption.IGNORE_CASE)
private val advice=Regex("""如何|教程|怎么|能否|可不可以|不要打开|别打开|(?:吗|么)[。？！?!]?$|[?？]|代码|实现|源码|报错|闪退|为何|为什么|写一个|开发|项目|工程|示例|[$`/\\\n]""")
private fun List<SkyTarget>.atApp(text:String):SkyTarget? {
    fun Char.wordChar()=this in 'A'..'Z' || this in 'a'..'z' || this.isDigit() || this=='_'
    val name=asSequence().flatMap {sequenceOf(it.label,it.pkg)+it.aliases.asSequence()}
        .filter {it.length>=2 && text.startsWith(it,true) && !(it.last().wordChar() && text.getOrNull(it.length)?.wordChar()==true)}
        .maxByOrNull {it.length} ?: return null
    return resolveApp(name)
}
internal fun List<SkyTarget>.requestedApps(task:String)=appVerb.findAll(task).mapNotNull {
    atApp(task.substring(it.range.last+1))
}.distinctBy {it.pkg}.toList()
internal fun List<SkyTarget>.firstRequestedApp(task:String)=requestedApps(task).firstOrNull()
private val inAppAction=Regex("查看|搜索|查找|切换|点击|计算|算出|找出|打开|读取|看看|查一下|输入")
private val nextStep=Regex("""^(?:然后|接着|再|继续|下一步)[，, ]*(?:点击|点按|向上滑|向下滑|切换到|返回上一页|查看当前页面|读取当前画面)""")
internal fun List<SkyTarget>.naturalPhoneTask(text:String,active:Boolean=false):String? {
    if(text.length !in 2..1200 || advice.containsMatchIn(text))return null
    if(active && nextStep.containsMatchIn(text))return text
    val prefix=directIntent.find(text) ?: return null
    val rest=text.drop(prefix.value.length).trimStart().trimStart('「','“','"')
    if(atApp(rest)==null)return null
    if(prefix.value.endsWith("在") || prefix.value.endsWith("用") || prefix.value.endsWith("去")){
        if(!inAppAction.containsMatchIn(rest))return null
    }
    return text
}

internal fun Context.launchSkyApp(target:SkyTarget){
    check(skyTarget(target.pkg)?.uid==target.uid){"应用已变更，请重新选择"}
    val intent=packageManager.getLaunchIntentForPackage(target.pkg) ?: error("找不到应用入口")
    check(intent.component?.packageName==target.pkg){"无法确定目标应用"}
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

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
        val app=info.activityInfo.applicationInfo
        skyTarget(app,home)?.localized(localizedLabels(app))
    }.distinctBy {it.pkg}.sortedBy {it.label}
}

@Composable internal fun DeviceSkyLauncher(task:String?,handoff:PhoneHandoff?,settings:SharedPreferences,mode:DeviceMode,engine:ModelEngine,
    model:String,endpoint:String,effortLevels:List<String>,key:()->String,dismiss:()->Unit,started:()->Unit,
    configure:(String,String)->Unit,standalone:Boolean=false){
    if(task==null)return
    val context=LocalContext.current
    val debug=context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0
    var targets by remember {mutableStateOf(emptyList<SkyTarget>())}
    var selected by remember {mutableStateOf<SkyTarget?>(null)}
    var follow by remember {mutableStateOf(true)}
    val canSpeak=remember(LocalSpeechModel.revision){SpeechOptions(context).preferred!=null}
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
    val binding=remember(task,handoff){SkyBinding.current(context)}
    val lastTask=remember(binding){binding.currentTask(context)}
    var channel by pref(settings,"phone.channel","自动")
    var brokerReady by remember {mutableStateOf(false)}
    var accessReady by remember {mutableStateOf(false)}
    val accessibility=channel=="无障碍" || (channel=="自动" && !brokerReady && accessReady)
    val ready=if(accessibility)accessReady else brokerReady
    var overlay by remember {mutableStateOf(false)}
    var failure by remember {mutableStateOf("")}
    var pending by remember {mutableStateOf<SkyLaunch?>(null)}
    var continuous by remember(task,handoff,selected){mutableStateOf(false)}
    var readOnly by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val configured=model.isNotBlank() && model!=offlineModel && endpoint.isNotBlank()
    val providerKey=remember(endpoint,engine){chatDigest("$engine:$endpoint")}
    var stream by pref(settings,"phone.realtime.$providerKey","off")
    var liveModel by pref(settings,"phone.liveModel.$providerKey","gpt-realtime-2.1")
    var plans by pref(settings,"phone.plan","on")
    var quick by pref(settings,"phone.quick","on")
    var barge by remember {mutableStateOf(false)}
    val canInterrupt=remember(LocalSpeechModel.revision){SpeechOptions(context).preferred==SpeechEngine.Vosk}
    val realtime=configured && !local && stream=="on"
    val selectedModel=if(realtime)liveModel.trim() else model
    val provider=if(local)"本机测试 · 127.0.0.1" else if(configured)selectedModel+" · "+endpoint.toUri().host.orEmpty() else "未选择模型"
    val protocol=if(realtime)"Realtime · WSS" else if(engine==ModelEngine.Codex)"Responses" else "Chat Completions"
    val supportsLow=!realtime && configured && !local && "low" in effortLevels
    val speedKey=remember(engine,endpoint,model){"phone.low."+chatDigest("$engine:$endpoint:$model")}
    var speed by pref(settings,speedKey,"off")
    val lowEffort=supportsLow && speed=="on"
    var testing by remember {mutableStateOf(false)}
    var probe by remember(model,endpoint,engine){mutableStateOf("")}
    fun leave(page:String)=configure(request,page)
    fun close(){if(picking)picking=false else if(pending==null)dismiss()}
    var resolving by remember {mutableStateOf(true)}
    LaunchedEffect(task,handoff){
        try {
            targets=withContext(Dispatchers.IO){context.skyTargets()}
            val app=handoff?.firstApp.orEmpty()
            if(app.isNotEmpty()){
                selected=targets.resolveApp(app)
                if(selected==null)failure="找不到唯一可用的「$app」，请指定起始应用"
            }else if(task.isNotBlank()){
                selected=targets.firstRequestedApp(task)
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failure="无法读取可启动的应用，请手动打开目标应用"}
        finally{resolving=false}
    }
    LaunchedEffect(mode) {
        while(true){
            accessReady=SkyAccessibility.connected!=null
            broker=DeviceAccess.brokerStatus()
            brokerReady=runCatching {DeviceAccess.brokerReady() && (mode!=DeviceMode.ROOT || Shizuku.getUid()==0)}.getOrDefault(false)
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
                check(config.handoff?.result?.isActive!=false){"任务已取消"}
                SkyDeviceService.start(context,config,data)
                config.handoff?.started=true
                started()
                dismiss()
            }.onFailure {failure=it.message ?: "无法启动设备操作"}
        }else failure="未共享屏幕，任务尚未开始"
    }
    val loop=continuous && selected!=null && !readOnly && !standalone && !local && !realtime
    val scopeApps=remember(follow,selected,request,targets){
        (listOfNotNull(selected)+if(follow)targets.requestedApps(request) else emptyList()).distinctBy {it.pkg}
    }
    val shortcut=!readOnly && quick=="on" && SkyQuickTap.parse(selected?.tapInstruction(request) ?: request)!=null
    val openOnly=if(follow && !readOnly)skyLaunchName(request)?.let {targets.resolveApp(it)} else null
    val standaloneIdle=request.isBlank() && !readOnly
    val canStart=!resolving && (handoff==null || request.isNotBlank()) && (local || configured || shortcut || standaloneIdle || openOnly!=null) && (follow || selected!=null) &&
        ready && overlay && !testing && pending==null
    val hint=when {
        !configured && !local -> "配置支持图片和工具调用的模型，或直接输入「点击 Count」"
        !ready -> "请启用无障碍或授权 Shizuku"
        else -> ""
    }
    WorkspaceDialog(::close,if(picking)"选择目标应用" else if(standalone)"phone-use" else "手机操作",text={
        if(picking){
            Column {
                AideInput(search,{search=it},hint="搜索应用名称或包名",clearable=true)
                val matches=targets.filter {it.label.contains(search.trim(),true) || it.pkg.contains(search.trim(),true)}
                Column(Modifier.heightIn(max=340.dp).verticalScroll(rememberScrollState())){
                    if(follow && search.isBlank())SettingsAction("使用当前前台应用","不预先打开应用"){
                        selected=null;failure="";picking=false
                    }
                    if(matches.isEmpty())Text("未找到匹配的应用")
                    matches.forEach {app->SettingsAction(app.label,app.pkg){
                        selected=app
                        failure=""
                        picking=false
                    }}
                }
            }
        }else Column(Modifier.verticalScroll(rememberScrollState())){
            Text("已绑定当前对话 · 浮窗任务和结果会写回，切换项目或对话即停止。",style=MaterialTheme.typography.bodyMedium)
            if(request.isBlank() && lastTask.isNotBlank())SettingsAction("接着上次请求执行",lastTask.take(48)){request=lastTask}
            SettingsChoice("操作通道",listOf("自动","无障碍","Shizuku"),channel,
                if(accessibility)"无障碍 · 逐步确认控件操作" else "优先使用已授权的 Shizuku 自动执行"){channel=it}
            if(channel!="Shizuku" && !accessReady)SettingsAction("开启无障碍",context.getString(R.string.sky_access_description)){
                runCatching {context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))}.onFailure {failure="请在系统设置中打开无障碍"}
            }
            SpeechInput(request,{request=it},Modifier.fillMaxWidth(),label="本次任务",limit=1200,owner=task,
                active=pending==null)
            Text("不限请求次数，每 $skySegmentMinutes 分钟确认是否继续共享。模型报完成后会再次读屏核验，可能增加用量。",style=MaterialTheme.typography.bodySmall)
            if(follow && selected==null && request.isNotBlank() && openOnly==null && targets.firstRequestedApp(request)==null)
                Text("请指定起始应用，或共享后自行切到目标应用。",style=MaterialTheme.typography.bodySmall)
            if(!standalone && !readOnly && !local && !realtime && selected!=null){
                SettingsSwitch("连续对话操作",loop,summary="仅限「"+scopeApps.joinToString("、"){it.label}+"」。完成后回到对话，直接说下一步。空闲 4 分钟或长按浮标停止共享。"){continuous=it}
            }
            SettingsSwitch("跨应用执行",follow,summary=if(loop && follow)"仅可切换到上方列出的应用" else if(follow)"助手可主动打开和切换普通应用，下一屏将继续共享" else "只操作指定应用"){follow=it}
            SettingsAction(if(follow)"起始应用" else "目标应用",selected?.let {it.label+" · "+it.pkg}
                ?: if(follow)"跟随当前前台 · 点此指定" else "点此选择应用",!resolving && pending==null){
                search=""
                picking=true
            }
            SettingsSwitch("悬浮窗语音",voice,canSpeak,summary=when{
                !canSpeak -> "请在设置 → 语音识别部署模型，仍可使用打字"
                voiceNote.isNotEmpty() -> voiceNote
                voice -> "点语音中断当前任务，说完自动执行"
                else -> "关闭语音也能直接在悬浮窗打字"
            }){on->
                if(!on || hasMicrophonePermission(context))voice=on
                else microphone.launch(Manifest.permission.RECORD_AUDIO)
            }
            if(standalone)SettingsAction("语音识别","部署或管理本地语音模型"){leave("语音识别")}
            if(voice)SettingsSwitch("说话打断",barge && canInterrupt,canInterrupt,
                summary=if(canInterrupt)"仅执行期间本机监听，说话暂停，确认后发送。噪声可能触发暂停" else "请安装并启用本地 Vosk 语音包"){barge=it}
            if(!readOnly && !accessibility && configured)SettingsSwitch("多步规划",plans=="on",summary="边规划边核验导航、搜索和应用切换，页面不符时重新读屏"){plans=if(it)"on" else "off"}
            if(!readOnly)SettingsSwitch("本地快捷点击",quick=="on",summary="如「点击 Count 3 次」，精确匹配唯一按钮，本地执行最多 5 次"){quick=if(it)"on" else "off"}
            if(!local && configured){
                SettingsSwitch("实时视觉连接",realtime,!testing && pending==null,
                    summary="复用同一服务的 Realtime 连接，画面明显变化时重新观察，可能增加用量"){
                    stream=if(it)"on" else "off"
                    probe=""
                }
                if(realtime)AideInput(liveModel,{if(!testing){liveModel=it.take(128);probe=""}},hint="实时模型 ID")
                if(supportsLow)SettingsSwitch("优先响应速度",lowEffort,!testing && pending==null,
                    summary="仅手机操作使用低推理强度，复杂任务可能需要更多尝试"){
                    speed=if(it)"on" else "off"
                    probe=""
                }
                SettingsAction(if(testing)"正在验证 API…" else "测试 API · $protocol",
                    provider+"\n"+probe.ifBlank {"仅发送测试图片，验证工具调用和图片回传"},!testing){
                    testing=true
                    probe=""
                    scope.launch {
                        try {
                            checkSkyApi(context,engine,endpoint,selectedModel,key(),lowEffort,realtime)
                            probe="已通过工具调用与图片读数测试"
                        }catch(e:TimeoutCancellationException){probe="测试超时，请检查模型服务"}
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){probe=skyFailure(e,"API 验证失败")}
                        finally {testing=false}
                    }
                }
            }else if(!local)SettingsAction("配置模型服务",hint){leave("模型服务")}
            SettingsSwitch("只观察",readOnly,summary=if(readOnly)"只读取画面，不执行输入"
                else if(follow)"可打开应用、点击、滑动、输入和返回" else "可点击、滑动、输入和返回"){readOnly=it}
            if(!ready && channel!="无障碍")SettingsAction("授权 Shizuku",broker){
                runCatching {Shizuku.requestPermission(4271)}.onFailure {failure="请先启动 Shizuku"}
            }
            if(!overlay)SettingsAction("允许悬浮窗","显示任务输出和操作入口"){
                runCatching {context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,("package:"+context.packageName).toUri()))}
                    .onFailure {failure="请在系统设置里允许 AIDE 显示在其他应用上层"}
            }
            if(debug && !configured)SettingsSwitch("本地 Qwen 测试",local,summary="调试用 · 127.0.0.1:19879 · 不发送密钥"){local=it}
            if(ready && overlay)Text((if(accessibility)"无障碍" else "Shizuku "+broker)+" · 悬浮窗就绪",style=MaterialTheme.typography.bodySmall)
            if(standalone && configured)SettingsAction("模型服务",provider){leave("模型服务")}
            if(standalone && !configured && !local)Text("本机模式支持打开应用、快捷点击。长按浮标停止共享。",style=MaterialTheme.typography.bodySmall)
            if(shortcut)Text("本次快捷点击仅在设备上处理。"+if(local || configured)"后续其他指令会把画面和控件文字发给 $provider。" else "未配置模型，仅支持快捷点击。",style=MaterialTheme.typography.bodySmall)
            else if(local || configured)Text("执行时将当前应用的画面与控件文字发送给 $provider。请隐藏通知，避开敏感页面。长按悬浮图标或面板标题可停止。",style=MaterialTheme.typography.bodySmall)
            if(failure.isNotBlank())Text(failure,color=MaterialTheme.colorScheme.error)
            else if(hint.isNotEmpty() && (configured || local))Text(hint)
        }
    },confirmButton={
        if(!picking)WorkbenchButton(onClick={
            runCatching {
                failure=""
                val review=ToolReviewGate(settings)
                check(review.permitted(phoneTool,org.json.JSONObject().put("task",request)) &&
                    review.deviceAllowed(SkyTool.Observe.wire,org.json.JSONObject())){"当前工具安全规则不允许自动手机操作"}
                val target=if(follow && (!loop || scopeApps.size>1))null else requireNotNull(selected)
                val token=if(local || !configured)"" else key()
                if(realtime)skyRealtimeUrl(endpoint,selectedModel) else if(!local && configured)skyServiceUrl(engine,endpoint)
                check(settings.getString("deviceMode",DeviceMode.STANDARD.name)==mode.name){"设备模式已改变，请重试"}
                check(!voice || hasMicrophonePermission(context)){"请重新授权麦克风或关闭悬浮窗语音"}
                check(binding==SkyBinding.current(context)){"当前对话已切换，请重新打开手机操作"}
                val first=target ?: openOnly ?: selected ?: if(follow && !readOnly)targets.firstRequestedApp(request) else null
                pending=SkyLaunch(target,voice,request.trim(),if(local)"Qwen3.5-0.8B" else selectedModel,
                    if(local)skyLocalEndpoint else if(configured)endpoint else "",token,readOnly,mode==DeviceMode.ROOT,if(local)ModelEngine.Codex else engine,first,handoff,lowEffort,
                    realtime,quick=="on",voice && canInterrupt && barge,accessibility=accessibility,binding=binding,chatLoop=loop,chatApps=if(loop)scopeApps else emptyList(),streamPlans=!debug || settings.getString("phone.streamPlan","on")=="on",plans=plans=="on" && configured && !accessibility && !readOnly)
                val manager=context.getSystemService(MediaProjectionManager::class.java)
                capture.launch(if(Build.VERSION.SDK_INT>=34)manager.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent())
            }.onFailure {pending=null;failure=it.message ?: "无法申请屏幕共享"}
        },enabled=canStart){Text(if(request.isBlank())"启动悬浮窗" else if(readOnly)"共享并观察" else if(accessibility)"共享并逐步执行" else "共享并自动执行")}
    },dismissButton={WorkbenchButton(::close){Text(if(picking)"返回" else "取消")}})
}
