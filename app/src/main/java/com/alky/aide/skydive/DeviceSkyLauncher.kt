package com.alky.aide

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val skyLocalEndpoint="http://127.0.0.1:19879/v1"
internal data class SkyTarget(val label:String,val pkg:String,val uid:Int){
    // Localized search metadata must not change the identity used for UID checks.
    var aliases:List<String> = emptyList()
        private set
    fun localized(names:List<String>)=apply {aliases=names}
}
// A session belongs to a conversation. Requests carry their own origin and
// optional result sink, never a persistent list of allowed launcher packages.
internal data class SkyRequest(val task:String,val handoff:PhoneHandoff?=null,val fromChat:Boolean=true)
internal class SkyLaunch(val voice:Boolean,val model:String,val endpoint:String,
    val key:String,val readOnly:Boolean,val engine:ModelEngine,
    val chatModel:String=model,val channel:String="自动",val lowEffort:Boolean=false,
    val realtime:Boolean=false,val quickTap:Boolean=true,val bargeIn:Boolean=false,
    val accessibility:Boolean=false,val binding:SkyBinding?=null,val plans:Boolean=false,val streamPlans:Boolean=true,
    val controlsOnly:Boolean=true,val virtual:Boolean=false,val capturePolicy:PhoneCapturePolicy?=null,val windowFallback:Boolean=false,val canvasClick:Boolean=false,val clientFactory:((Boolean)->TurnEngine)?=null,
    val speechSource:suspend (Context,()->Unit,()->Unit,(String)->Unit)->String={ctx,ready,onset,partial->
        OfflineDictation {kotlinx.coroutines.withContext(Dispatchers.Main.immediate){onset()}}.listen(ctx,ready,partial)
    })

internal class PhoneHandoff(val firstApp:String,val parent:PhoneParent?=null,
    val direct:Boolean=false,reportUsage:((ContextUsage)->Unit)?=null,val card:String="",val screen:PhoneScreen?=null){
    @Volatile var reportUsage=reportUsage
        private set
    val result=CompletableDeferred<String>()
    init {result.invokeOnCompletion {this.reportUsage=null}}
    val progress=kotlinx.coroutines.flow.MutableStateFlow("")
    var started=false
}

internal fun List<SkyTarget>.resolveApp(query:String):SkyTarget? {
    val name=query.trim()
    if(name.isBlank())return null
    return singleOrNull {it.pkg==name} ?: singleOrNull {app->
        app.label.equals(name,true) || app.aliases.any {it.equals(name,true)}
    }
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
private val politeStart=Regex("""^(?:(?:请你|请|帮我|替我|麻烦你|麻烦|直接|先|再|接着|然后|在手机上|用手机|please\s+)\s*)+""",RegexOption.IGNORE_CASE)
private val appVerb=Regex("""打开|进入|启动|切换到|切到|回到|转到|(?:然后|再|接着|随后)(?:到|查看|浏览|读取)|前往|使用|在|用|去|从|结合|参考|对照|再看|对比|以及|\b(?:open|launch|switch to|go to|use|using|in|on|from|then (?:check|show|read|browse))\b""",RegexOption.IGNORE_CASE)
private val readIntent=Regex("""查看|看看|查一下|查询|浏览|读取|对比|比较|\b(?:check|show|browse|read|compare|search(?=\s+.+\s+for\b))\b""",RegexOption.IGNORE_CASE)
private val beforeApp=Regex("""^(?:搜索|查找|查询|查看|浏览|对比|比较|\b(?:search|find|look up|read|check|compare|show|browse)\b)""",RegexOption.IGNORE_CASE)
private val coordinated=Regex("""对比|比较|结合|汇总|合计|综合|对照|\b(?:compare|combine|aggregate|summarize|total)\b""",RegexOption.IGNORE_CASE)
private val joinApp=Regex("""和|与|跟|、|\b(?:and|with|versus|vs)\b""",RegexOption.IGNORE_CASE)
private val advice=Regex("""如何|教程|怎么|能否|可不可以|不要打开|别打开|(?:吗|么)[。？！?!]?$|[?？]|代码|实现|源码|报错|闪退|为何|为什么|写一个|开发|项目|工程|示例|区别|优缺点|哪个更好|[$`/\\\n]|\b(?:how|why|tutorial|code|implement|debug|project|crash|example|difference|better)\b""",RegexOption.IGNORE_CASE)
private val unsafeIntent=Regex("""密码|验证码|密钥|付款|支付|转账|下单|购买|授权|删除|卸载|发给|发送|提交|登录|发布|清空|格式化|不要操作|禁止操作|\b(?:password|passcode|buy|pay|transfer|delete|uninstall|send|post|submit|sign in|log in|approve|grant|do not|don't)\b""",RegexOption.IGNORE_CASE)
private val quoted=Regex("""(?:「[^」\n]*」|『[^』\n]*』|“[^”\n]*”|"[^"\n]*")""")
// Keep offsets so the application immediately after a verb can itself be quoted.
// Text in a search string must never expand the plan's set of launcher targets.
private fun maskLiterals(text:String)=quoted.replace(text){"·".repeat(it.value.length)}
private val appSuffix=Regex("""^(?:里|内|中|的|上|列表|找到|找出|列出|识别|填写|填入|新建|创建|记录|添加|再|然后|并|和|与|跟|到|搜索|搜一下|查|看|点击|点按|浏览|对比|比较|读取|输入|切换|计算|算出|打开|应用|软件|APP)""",RegexOption.IGNORE_CASE)
private fun List<SkyTarget>.atApp(text:String):String? {
    val exact=quoted.matchAt(text,0)?.value?.drop(1)?.dropLast(1)
    fun Char.wordChar()=this in 'A'..'Z' || this in 'a'..'z' || this.isDigit() || this=='_'
    val name=asSequence().flatMap {sequenceOf(it.label,it.pkg)+it.aliases.asSequence()}
        .filter {it.length>=2 && (if(exact!=null)exact.equals(it,true) else text.startsWith(it,true))}
        .maxByOrNull {it.length} ?: return null
    if(exact!=null)return name
    val next=text.getOrNull(name.length)
    if(next=='.' && text.getOrNull(name.length+1)?.wordChar()==true)return null
    if(next!=null && (next.isLetterOrDigit() || next=='_') &&
        (name.last().wordChar() && next.wordChar() || !appSuffix.containsMatchIn(text.drop(name.length))))return null
    return name
}
// A duplicate title must not be treated as absence of an installed app. In
// particular, never turn an ambiguous local query into an online search.
private data class AppMention(val offset:Int,val target:SkyTarget?)
private fun List<SkyTarget>.appMentions(task:String):List<AppMention> {
    if(isEmpty())return emptyList()
    val masked=maskLiterals(task)
    val verbs=appVerb.findAll(masked).toMutableList()
    val start=politeStart.find(masked)?.range?.last?.plus(1) ?: 0
    readIntent.matchAt(masked,start)?.let {verbs+=it}
    if(coordinated.containsMatchIn(masked))verbs+=joinApp.findAll(masked)
    if(masked.startsWith("从",start))verbs+=Regex("到").findAll(masked)
    return verbs.sortedBy {it.range.first}.mapNotNull {verb->
        atApp(task.substring(verb.range.last+1).trimStart())?.let {AppMention(verb.range.first,resolveApp(it))}
    }
}
internal fun List<SkyTarget>.requestedApps(task:String)=appMentions(task).mapNotNull {it.target}.distinctBy {it.pkg}
internal fun List<SkyTarget>.firstRequestedApp(task:String)=appMentions(task).firstOrNull()?.target
private val inAppAction=Regex("""画一个点|画个点|点一下|标一个点|查看|提取|找到|识别|列出|填写|填入|新建|创建|记录|添加|搜索|搜一下|查找|查询|浏览|切换|点击|点按|计算|算出|找出|打开|启动|进入|读取|看看|查一下|输入|对比|比较|翻页|滑动|滚动|\b(?:search|find|read|look up|compare|browse|check|show|scroll|tap|open|launch|switch|go to|fill|create|draft)\b""",RegexOption.IGNORE_CASE)
private val noteDelivery=Regex("""保存到|粘贴到|存到|写入|存入|记录到|整理到|写到|保存在|(?:整理|制作|生成|写|创建|做|准备|新建).{0,100}(?:一篇|一份|一则|图文|带图|配图|新笔记)""")
internal fun List<SkyTarget>.externalNoteTask(text:String):Boolean =
    ResearchGoal.onDevice(text) && (noteDelivery.containsMatchIn(maskLiterals(text)) || appMentions(text).isEmpty())
internal fun List<SkyTarget>.internalResearchTask(text:String):Boolean =
    ResearchGoal.matches(text) && !ResearchGoal.onDevice(text) && appMentions(text).isEmpty()
private val nextStep=Regex("""^(?:然后|接着|再|继续|下一步)[，, ]*(?:点击|点按|向上滑|向下滑|切换到|返回上一页|查看当前页面|读取当前画面)""")
internal fun List<SkyTarget>.naturalPhoneTask(text:String,active:Boolean=false):String? {
    if(text.length !in 2..1200 || unsafeIntent.containsMatchIn(text))return null
    if(externalNoteTask(text) || internalResearchTask(text))return text
    val masked=maskLiterals(text)
    if(advice.containsMatchIn(masked))return null
    if(active && nextStep.containsMatchIn(text))return text
    val command=text.replaceFirst(politeStart,"")
    val first=appMentions(command).firstOrNull() ?: return null
    if(first.target==null || first.offset!=0 && !beforeApp.containsMatchIn(command))return null
    if(!inAppAction.containsMatchIn(masked) && skyLaunchName(text)==null)return null
    return text
}

// Keep the no-model fast path narrow. A broader goal may also require the
// parent to resolve earlier references, use project tools or deliver a file.
internal fun List<SkyTarget>.localPhoneShortcut(task:String):Boolean {
    if(SkyQuickTap.parse(task)!=null)return true
    if(skyLaunchName(task)?.let(::resolveApp)!=null)return true
    val first=firstRequestedApp(task) ?: return false
    return SkyQuickTap.parse(first.tapInstruction(task))!=null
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

internal const val phonePage="phone-use"
internal const val phoneOff="关闭"
internal const val phoneWatch="仅观察"
internal const val phoneControl="允许操作"

internal fun SharedPreferences.phoneAccess():String {
    val groups=getString("toolGroups",toolGroups.keys.joinToString(",")).orEmpty().split(',')
    if("手机操作" !in groups || phoneTool in getString("agentDeniedTools","").orEmpty().split(','))return phoneOff
    return getString("phone.access",null)?.takeIf {it==phoneWatch || it==phoneControl} ?: phoneOff
}

internal fun SharedPreferences.setPhoneAccess(value:String){
    val groups=getString("toolGroups",toolGroups.keys.joinToString(",")).orEmpty().split(',').filter {it.isNotEmpty()}.toSet()
    val change=edit().putString("phone.access",value)
    if(value==phoneOff)change.putString("toolGroups",(groups-"手机操作").joinToString(","))
    else {
        change.putString("toolGroups",(groups+"手机操作").joinToString(","))
        change.putString("agentDeniedTools",getString("agentDeniedTools","").orEmpty().split(',').filter {it!=phoneTool && it.isNotEmpty()}.joinToString(","))
    }
    change.apply()
}

internal fun phoneChannel(channel:String,broker:Boolean,accessibility:Boolean):String?=when {
    channel=="Root" -> "Root"
    (channel=="自动" || channel=="无障碍") && accessibility -> "无障碍"
    (channel=="自动" || channel=="Shizuku") && broker -> "Shizuku"
    else -> null
}

internal fun SharedPreferences.activePhoneChannel()=phoneChannel(getString("phone.channel","自动").orEmpty(),
    runCatching {DeviceAccess.brokerReady()}.getOrDefault(false),SkyAccessibility.connected!=null)

internal const val phoneDisplayKey="phone.display"
internal fun SharedPreferences.usePhoneDisplay()=getString(phoneDisplayKey,"主屏")=="虚拟屏"
internal fun SharedPreferences.controlsOnly()=usePhoneDisplay() || getString("phone.share","off")!="on"
internal fun SharedPreferences.canStartVirtualPhone():Boolean = phoneAccess()==phoneControl &&
    virtualChannel(getString("phone.channel","自动").orEmpty())!=null

// A root-backed Shizuku is usable when explicitly selected. Keep it distinct
// from Root: losing this binder must never start su or switch to display 0.
internal fun virtualChannel(request:String,brokerUid:Int?=runCatching {
    if(DeviceAccess.brokerReady())rikka.shizuku.Shizuku.getUid() else null
}.getOrNull(),accessibility:Boolean=SkyAccessibility.connected!=null,sdk:Int=Build.VERSION.SDK_INT):String? =
    if(!accessibility || sdk<34)null else when(request){
        "Root"->"Root"
        "Shizuku"->when(brokerUid){0->"ShizukuRoot";2000->"Shizuku";else->null}
        "自动"->"Shizuku".takeIf {brokerUid==2000}
        else->null
    }

// Snapshot the user's settings separately from the one-shot display choice.
// Never turn an approval into a persistent display or capture permission.
internal enum class PhonePixels { Controls, Window, Projection }
internal data class PhoneCapturePolicy(
    val preferredVirtual:Boolean,val share:Boolean,val windowVision:Boolean,val pixels:PhonePixels
){
    fun matches(prefs:SharedPreferences)=preferredVirtual==prefs.usePhoneDisplay() &&
        share==(prefs.getString("phone.share","off")=="on") &&
        windowVision==(prefs.getString("phone.windowVision","off")=="on")
}

internal fun phonePixels(virtual:Boolean,share:Boolean,channel:String,windowReady:Boolean):PhonePixels=when{
    virtual || !share -> PhonePixels.Controls
    windowReady -> PhonePixels.Window
    // Privileged transports supply their own verified foreground tree. Do
    // not start a full display recording when a window cannot be isolated.
    channel=="Root" || channel=="Shizuku" -> PhonePixels.Controls
    else -> PhonePixels.Projection
}

internal fun SkyLaunch.validFor(prefs:SharedPreferences):Boolean {
    if(binding==null)return true
    val provider=chatDigest("$engine:$endpoint")
    if(chatModel!=offlineModel && endpoint.isNotBlank()){
        if((prefs.getString("phone.realtime.$provider","off")=="on")!=realtime)return false
        if(realtime && prefs.getString("phone.liveModel.$provider","gpt-realtime-2.1").orEmpty().trim()!=model)return false
    }
    val validCapture=capturePolicy?.matches(prefs) ?: (virtual==prefs.usePhoneDisplay() &&
        prefs.controlsOnly()==controlsOnly && (!accessibility || !controlsOnly ||
            (prefs.getString("phone.windowVision","off")=="on")==windowFallback))
    return validCapture && prefs.phoneAccess()==(if(readOnly)phoneWatch else phoneControl) &&
        prefs.getString("phone.channel","自动")==channel &&
        (!windowFallback || (prefs.getString("phone.canvasClick","off")=="on")==canvasClick) &&
        prefs.getString("url","")==endpoint && prefs.getString("modelEngine",ModelEngine.Native.name)==engine.name &&
        prefs.getString("chatModel",prefs.getString("model","").orEmpty().ifBlank {offlineModel})==chatModel &&
        (!voice || prefs.getString("phone.voice","off")=="on") &&
        (!bargeIn || prefs.getString("phone.barge","off")=="on")
}

@Composable internal fun DeviceSkyLauncher(task:String?,handoff:PhoneHandoff?,settings:SharedPreferences,engine:ModelEngine,
    model:String,endpoint:String,effortLevels:List<String>,key:()->String,dismiss:()->Unit,started:()->Unit,
    configure:(String)->Unit,standalone:Boolean=false){
    if(task==null)return
    val context=LocalContext.current
    val binding=remember(task,handoff){handoff?.parent?.binding ?: SkyBinding.current(context)}
    val request=remember(task,handoff){SkyRequest(task.trim(),handoff,!standalone)}
    var pending by remember {mutableStateOf<SkyLaunch?>(null)}
    fun fail(message:String){
        if(handoff!=null)handoff.result.complete("本轮已停止 · "+message)
        else android.widget.Toast.makeText(context,chatLabel(message),android.widget.Toast.LENGTH_SHORT).show()
        dismiss()
    }
    fun launchSession(config:SkyLaunch,data:Intent?){
        try {
            check(handoff?.result?.isActive!=false && binding==SkyBinding.current(context)){"当前对话已切换"}
            check(config.validFor(settings)){"手机操作设置已改变，请重试"}
            SkyDeviceService.start(context,config,data,request)
            handoff?.started=true
            started()
            dismiss()
        }catch(e:Exception){fail(e.message ?: "无法启动手机操作")}
    }
    val capture=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val config=pending
        pending=null
        val data=result.data
        if(config==null || result.resultCode!=Activity.RESULT_OK || data==null){
            if(handoff!=null){handoff.result.complete("未共享屏幕，任务未启动");dismiss()}
            else fail("未共享屏幕，任务未启动")
        }else launchSession(config,data)
    }
    var choices by remember(request){mutableStateOf(emptyList<SkyTarget>())}
    var notePreference by pref(settings,NoteTargets.preference,"")
    if(choices.isNotEmpty()){
        var selected by remember(choices){mutableStateOf(choices.first())}
        WorkspaceDialog(dismiss,uiString(R.string.chat_note_choose),text={
            Column {
                SettingsChoice(uiString(R.string.chat_note_target),choices.map {it.label},selected.label,
                    uiString(R.string.chat_note_clipboard)){name->
                    selected=choices.first {it.label==name}
                }
            }
        },confirmButton={WorkbenchButton({choices=emptyList();notePreference=selected.pkg}){Text(uiString(R.string.chat_note_continue))}},
            dismissButton={WorkbenchButton(dismiss){Text(uiString(R.string.chat_cancel))}})
    }
    LaunchedEffect(request,notePreference){
        if(pending!=null)return@LaunchedEffect
        try {
            val access=settings.phoneAccess()
            val virtual=handoff?.screen?.let {it==PhoneScreen.Virtual} ?: settings.usePhoneDisplay()
            val channel=if(virtual)virtualChannel(settings.getString("phone.channel","自动").orEmpty())
                else settings.activePhoneChannel()
            if(virtual){
                if(access!=phoneControl || channel==null){
                    fail(when {
                        access!=phoneControl->"请在 phone-use 设置中选择允许操作"
                        Build.VERSION.SDK_INT<34->"虚拟屏需要 Android 14 或更高版本"
                        SkyAccessibility.connected==null->"请在系统无障碍设置中启用 AIDE，再重试虚拟屏任务"
                        DeviceAccess.rootBroker()->"Shizuku 以 Root 运行，请在 phone-use 中明确选择 Shizuku 或 Root"
                        else->"虚拟屏需要已授权的 Shizuku 或 Root，未操作主屏"
                    })
                    if(handoff==null)configure(phonePage)
                    return@LaunchedEffect
                }
                if(request.task.isBlank() || handoff?.card.isNullOrBlank()){
                    if(standalone)context.startActivity(Intent(context,Studio::class.java).setAction(Intent.ACTION_SEND)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    fail("请在对话中发送虚拟屏幕任务")
                    return@LaunchedEffect
                }
            }
            val apps=if(!virtual && (ResearchGoal.onDevice(request.task) || ResearchGoal.matches(request)))
                withContext(Dispatchers.IO){context.skyTargets()} else emptyList()
            val external=!virtual && apps.externalNoteTask(request.task)
            val research=!virtual && !external && request.handoff?.firstApp.isNullOrBlank() && apps.internalResearchTask(request.task)
            if(external && (access!=phoneControl || SkyAccessibility.connected==null || !Settings.canDrawOverlays(context))){
                android.widget.Toast.makeText(context,uiString(R.string.chat_note_needs),android.widget.Toast.LENGTH_LONG).show()
                configure(phonePage)
                return@LaunchedEffect
            }
            if(access==phoneOff || (research && access!=phoneControl) ||
                (!research && (channel==null || !virtual && !Settings.canDrawOverlays(context)))){
                configure(phonePage)
                return@LaunchedEffect
            }
            val review=ToolReviewGate(settings)
            check(review.permitted(phoneTool,JSONObject().put("task",task)) &&
                review.deviceAllowed(SkyTool.Observe.wire,JSONObject())){"当前工具安全规则不允许手机操作"}
            check(request.task.length<=1200){"请将手机指令缩短至 1200 字以内"}
            val configured=model.isNotBlank() && model!=offlineModel && endpoint.isNotBlank()
            val quick=settings.getString("phone.quick","on")=="on"
            val readOnly=access==phoneWatch
            if((research || external) && !configured){configure("模型服务");return@LaunchedEffect}
            if(external){
                val options=withContext(Dispatchers.IO){NoteTargets.apps(context,ResearchGoal.illustrated(task))}
                if(options.isEmpty()){fail("未找到可接收这类资料的笔记应用");return@LaunchedEffect}
                if(NoteTargets.resolve(options,task,notePreference)==null){
                    choices=options
                    return@LaunchedEffect
                }
            }
            if(!configured && request.task.isNotEmpty()){
                val local=!readOnly && (skyLaunchName(request.task)!=null || quick && (SkyQuickTap.parse(request.task)!=null ||
                    withContext(Dispatchers.IO){
                        context.skyTargets().firstRequestedApp(request.task)?.let {SkyQuickTap.parse(it.tapInstruction(request.task))}!=null
                    }))
                if(!local){configure("模型服务");return@LaunchedEffect}
            }
            val provider=chatDigest("$engine:$endpoint")
            val live=configured && settings.getString("phone.realtime.$provider","off")=="on"
            val selected=if(live)settings.getString("phone.liveModel.$provider","gpt-realtime-2.1").orEmpty().trim() else model
            if(configured && (!live || runCatching {skyRealtimeUrl(endpoint,selected)}.isFailure))skyServiceUrl(engine,endpoint)
            val voice=!virtual && settings.getString("phone.voice","off")=="on" && hasMicrophonePermission(context) && SpeechOptions(context).preferred!=null
            val debug=context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0
            val share=settings.getString("phone.share","off")=="on"
            val windowVision=settings.getString("phone.windowVision","off")=="on"
            val windowReady=Build.VERSION.SDK_INT>=34 && SkyAccessibility.connected!=null
            // Do not introduce a projection prompt on Android 10–13 when a broker is ready.
            val pixels=phonePixels(virtual,share && !(channel=="无障碍" && !windowReady &&
                settings.getString("phone.channel","自动")=="自动" && DeviceAccess.brokerReady()),channel.orEmpty(),windowReady)
            val policy=PhoneCapturePolicy(settings.usePhoneDisplay(),share,windowVision,pixels)
            val direct=pixels!=PhonePixels.Projection
            val config=SkyLaunch(voice,selected,endpoint,if(configured)key() else "",readOnly,engine,
                chatModel=model,channel=settings.getString("phone.channel","自动").orEmpty(),
                lowEffort="low" in effortLevels && settings.getString("phone.low."+chatDigest("$engine:$endpoint:$model"),"off")=="on",
                realtime=live,quickTap=quick,bargeIn=voice && SpeechOptions(context).preferred==SpeechEngine.Vosk && settings.getString("phone.barge","off")=="on",
                controlsOnly=direct,virtual=virtual,capturePolicy=policy,accessibility=virtual || channel=="无障碍",binding=binding,
                canvasClick=settings.getString("phone.canvasClick","off")=="on",
                windowFallback=windowReady && direct && (pixels==PhonePixels.Window || windowVision),streamPlans=!debug || settings.getString("phone.streamPlan","on")=="on",
                plans=settings.getString("phone.plan","on")=="on" && configured && (channel!="无障碍" || direct) && !readOnly)
            if(research){
                check(binding==SkyBinding.current(context) && config.validFor(settings)){"当前对话或权限已更改"}
                ResearchRun.start(context,config,request)
                handoff?.started=true
                started()
                dismiss()
                return@LaunchedEffect
            }
            if(config.controlsOnly){
                launchSession(config,null)
                return@LaunchedEffect
            }
            pending=config
            val manager=context.getSystemService(MediaProjectionManager::class.java)
            capture.launch(if(Build.VERSION.SDK_INT>=34)manager.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent())
        }catch(e:CancellationException){throw e}
        catch(e:Exception){pending=null;fail(e.message ?: "无法申请屏幕共享")}
    }
}
