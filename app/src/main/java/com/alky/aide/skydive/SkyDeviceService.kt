package com.alky.aide

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.graphics.Point
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

// Only thrown when no platform action was invoked. Unknown outcomes and
// explicit refusals never enter the replan path.
internal class SkyUnsent:IllegalStateException("当前控件无法接收该操作")
private class SkyChanged:IllegalStateException("画面持续变化，请在稳定后重试")
internal fun hasPhoneControls(raw:String)=raw.lineSequence().any {
    "] " in it || it.startsWith("Scrollable [") && ("]#list" in it || "]#panel" in it)
}

private class SkyEmptyWindow:IllegalStateException()
private val transientWindowErrors=setOf(skyStaleFrame,"窗口在观察时发生变化","无法确认键盘位置，请先关闭键盘",
    "无法读取当前窗口","控件发生变化，请重新观察","暂时无法读取控件，请关闭其他自动化工具","前台窗口已改变","请打开单个全屏应用","找不到当前应用窗口","无法确定唯一前台窗口","前台应用不一致")
private class SkySwitch:IllegalStateException("前台窗口已切换")

private class DevicePort(
    val context:Context, val config:SkyLaunch, val api:SkyInput,
    val screen:Point, private val capture:SkyCapture?, private val panel:SkyOverlay?, val virtual:PhoneDisplay?=null,
    val stopSharing:suspend ()->Unit
):SkydivePort {
    val overlay get()=checkNotNull(panel)
    suspend fun state(text:String){
        if(virtual!=null)virtual.session?.state(text) else overlay.state(text)
    }
    suspend fun present(prompt:SkyPrompt){
        if(virtual!=null)state(prompt.detail.substringAfter('\n').take(96)) else overlay.present(prompt)
    }
    suspend fun approve(prompt:SkyPrompt)=if(virtual!=null)checkNotNull(virtual.session).ask(prompt.detail) else overlay.approve(prompt)
    private val trace=context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0
    fun timing(stage:String,start:Long){
        if(trace)Log.d("SkyTiming","$stage ms="+(SystemClock.elapsedRealtime()-start))
    }
    private val review=ToolReviewGate(context.getSharedPreferences("studio",Context.MODE_PRIVATE))
    private fun checkPolicy(tool:SkyTool){
        check(review.deviceAllowed(tool.wire,JSONObject())){"当前安全规则不允许此手机操作"}
    }
    val route=SkyModelRoute(config.realtime,config.controlsOnly)
    private val windowCapture=config.capturePolicy?.pixels==PhonePixels.Window
    private val visual=if(config.windowFallback && config.controlsOnly && Build.VERSION.SDK_INT>=34)SkyAccessibility.connected?.let {service->
        SkyVisual(service,screen,{panel?.mask() ?: android.graphics.Rect()},virtual){
            val settings=context.getSharedPreferences("studio",0)
            api.ready && !route.windowImagesRejected && SkyAccessibility.connected===service &&
                (windowCapture || settings.getString("phone.windowVision","off")=="on") &&
                settings.phoneAccess()!=phoneOff && config.validFor(settings)
        }
    } else null
    private var visualWindow:String?=null
    private var approvedPoint:Pair<SkyAction,SkyFrame>?=null
    fun requestVisual():Boolean {
        if(visual==null || route.windowImagesRejected || window==visualWindow)return false
        visualWindow=window
        return true
    }
    fun confirmPoint(prompt:SkyPrompt){
        val action=prompt.action
        if(action.op!=SkyTool.Tap || !prompt.frame.windowImage)return
        val x=action.coordinates.getValue("x")
        val y=action.coordinates.getValue("y")
        if(SkyDeviceRules.buttonAt(prompt.frame.controls,x,y)==null)
            approvedPoint=action to prompt.frame
    }
    val changed get()=!route.controlsOnly && capture?.changed==true
    fun pause(){capture?.pause()}
    suspend fun awaitChange(ms:Long){if(!route.controlsOnly && capture!=null)capture.awaitChange(ms) else delay(ms)}
    private var expected:SkyTarget?=null
    private var app:SkyTarget?=null
    var handoff:PhoneHandoff?=null
    var parent:PhoneParent?=null
    val explicit get()=handoff?.direct!=false
    private var apps=emptyList<SkyTarget>()
    private var appBeforeReturn:SkyTarget?=null
    private var destinations=emptyList<SkyTarget>()
    private var window=""
    override val target get()=checkNotNull(app).pkg
    suspend fun progress(run:SkyProgress,state:String){
        val text="$state · ${run.label}"
        handoff?.takeIf {it.result.isActive}?.progress?.value=text
        state(text)
    }
    override fun authorized(tool:SkyTool)=(!config.readOnly || tool==SkyTool.Observe) &&
        (if(config.virtual)virtual?.ready==true else Settings.canDrawOverlays(context)) && api.ready
    fun reset(){
        if(api is AccessibilityInput)api.skyInterrupt()
        app=null;window="";expected=null;afterInput=false;visualWindow=null;approvedPoint=null;destinations=emptyList()
    }
    fun releaseTurn(){
        approvedPoint=null
        // A reconnect does not end this request. Keep read-back state only
        // until the request completes, is replaced, or switches applications.
        if(api is AccessibilityInput)api.expireTicket() else api.skyInterrupt()
    }
    fun appHints(task:String)=apps.requestedApps(task)
    fun rememberTarget(){appBeforeReturn=app}
    suspend fun prepare(request:SkyRequest):SkyTarget? {
        check(review.permitted(phoneTool,JSONObject().put("task",request.task))){"安全规则已禁止手机操作"}
        if(config.readOnly)return null
        // The previous request's starting app never limits the next request.
        apps=withContext(Dispatchers.IO){context.skyTargets()}
        val hint=request.handoff?.firstApp.orEmpty()
        destinations=apps.requestedApps(request.task)
        val destination=if(hint.isNotBlank())apps.resolveApp(hint) ?: apps.firstRequestedApp(request.task)
            ?: throw SkyPause("无法确定应用，请使用准确名称或包名")
            else apps.firstRequestedApp(request.task) ?: appBeforeReturn.takeIf {request.fromChat}
        if(destination!=null)openApp(destination)
        else if(config.virtual)error("虚拟屏幕没有前台应用，请指明需要打开的应用")
        return destination
    }
    suspend fun launchOnly(task:String):String? {
        if(config.readOnly)return null
        val query=skyLaunchName(task) ?: return null
        val destination=apps.resolveApp(query) ?: return null
        if(expected!=destination)openApp(destination)
        verifyLaunch()
        check(target==destination.pkg){"无法核实目标应用"}
        return "已核验 · 已打开 "+destination.label
    }
    private suspend fun openApp(destination:SkyTarget){
        currentCoroutineContext().ensureActive()
        checkPolicy(SkyTool.OpenApp)
        api.skyInterrupt()
        handoff?.progress?.value="打开 "+destination.label
        state("打开 "+destination.label)
        if(virtual!=null){
            checkDevice()
            virtual.launch(destination)
        }else withContext(Dispatchers.Main.immediate){
            checkDevice()
            context.launchSkyApp(destination)
        }
        expected=destination
        delay(90)
    }
    fun checkDevice(){
        check(!config.voice || hasMicrophonePermission(context)){"手机操作设置或权限已改变"}
        check(handoff?.result?.isCancelled!=true){"任务已取消"}
        check(config.binding==null || config.binding==SkyBinding.current(context)){"当前对话已切换"}
        check(context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            authorized(SkyTool.Observe)){"设备锁定或授权已改变"}
    }

    fun guard(){
        checkDevice()
        val bound=checkNotNull(app)
        if(windowKey(bound)==window)return
        // Never apply a proposal to another window. An activity transition
        // invalidates the observation, not the entire task.
        val foreground=foreground()
        if(foreground!=null && foreground!=bound.pkg)throw SkySwitch()
        if(context.skyTarget(bound.pkg)?.uid!=bound.uid)throw SkySwitch()
        throw SkyChanged()
    }

    private fun foreground()=try {api.skyForeground()}catch(_:IllegalStateException){null}
    private fun windowKey(target:SkyTarget)=try {api.skyWindow(target.pkg,target.uid)}catch(_:IllegalStateException){null}

    private suspend fun verifyLaunch(){
        withTimeout(10000){
            while(true){
                bind()
                try {guard();return@withTimeout}
                catch(_:SkyChanged){delay(80)}
            }
        }
    }

    // Only watch while a model request is in flight. A device action can itself open
    // another Activity. Rebind before observing its result, never reuse the previous input ticket.
    suspend fun <T> guarded(block:suspend ()->T):T=coroutineScope {
        guard()
        val watcher=launch {
            var nextGuard=SystemClock.elapsedRealtime()+900
            while(isActive){
                delay(90)
                if(changed)throw SkyChanged()
                if(SystemClock.elapsedRealtime()>=nextGuard){
                    guard()
                    nextGuard=SystemClock.elapsedRealtime()+900
                }
            }
        }
        try {block().also {guard();if(changed)throw SkyChanged()}} finally {watcher.cancelAndJoin()}
    }

    private var afterInput=false
    private suspend fun bind(){
        // A new app is bound on an explicit launch or at the start of a request.
        // Incidental foreground changes never transfer an unfinished action.
        val rebind=afterInput
        afterInput=false
        var fixed=expected ?: app
        if(fixed!=null && !rebind && expected==null){
            checkDevice()
            if(windowKey(fixed)==window)return
        }
        var waiting=false
        while(true){
            currentCoroutineContext().ensureActive()
            checkDevice()
            val pkg=foreground()
            if(expected==null && fixed!=null && pkg!=null && pkg!=fixed.pkg){
                // Only follow a link/intent directly after an action, to a destination
                // named in this task. A random foreground switch never inherits input.
                val next=destinations.singleOrNull {it.pkg==pkg}
                if(!rebind || next==null || context.skyTarget(pkg)?.uid!=next.uid)throw SkySwitch()
                checkPolicy(SkyTool.OpenApp)
                fixed=next
                expected=next
            }
            val next=if(pkg==null || (fixed!=null && pkg!=fixed.pkg))null
                else context.skyTarget(pkg)?.takeIf {fixed==null || it.uid==fixed.uid}
            if(next!=null && virtual!=null && virtual.target?.pkg!=next.pkg)virtual.confirm(next)
            val key=next?.let(::windowKey)
            if(next==null || key==null){
                if(!waiting)state(if(fixed==null)"请切换到要操作的应用" else "正在打开应用")
                waiting=true
                delay(if(fixed!=null)90 else 300)
                continue
            }
            // Let the insets of a newly opened Activity settle (notably its IME).
            if(rebind && app!=null && window!=key)delay(160)
            expected=null
            app=next
            window=key
            if(virtual==null)overlay.app(next.label) else state("已定位 · "+next.label)
            return
        }
    }

    override suspend fun afterAction(before:SkyFrame,tool:SkyTool):SkyFrame {
        // A search input can be intentionally redacted. Its paired result
        // check already waits for asynchronous suggestions.
        // Only retry the read side of a dispatched action. Never replay input.
        suspend fun verify():SkyFrame {
            for(attempt in 0..2){
                try {return observe()}
                catch(e:IllegalStateException){
                    if(attempt==2 || e !is SkyChanged && e.message !in transientWindowErrors)throw e
                    checkDevice()
                    state("页面切换中，重新核验")
                    delay(160L shl attempt)
                }
            }
            error("未取得新画面")
        }
        if(tool==SkyTool.Type || tool==SkyTool.OpenApp)return verify()
        return observeSkyEffect(before,::awaitChange,::verify)
    }
    override suspend fun observe():SkyFrame {
        state(if(virtual==null)"检查前台" else "正在核验副屏窗口")
        // Wait for a verified target, then tolerate a short splash / content
        // gap. Only retry observation, including after an already dispatched tap.
        val wait=when {expected!=null->9000L;app==null->skyIdleMs;else->4500L}
        if(withTimeoutOrNull(wait){bind()}==null){
            if(expected==null)throw SkyPause("等待前台窗口超时，请核对页面")
            // Cold launches can exceed nine seconds. Keep waiting only for
            // this exact package and uid, without issuing another launch.
            state("继续等待目标应用")
            withTimeout(12000){bind()}
        }
        val start=SystemClock.elapsedRealtime()
        for(attempt in 0..6){
            currentCoroutineContext().ensureActive()
            try {
                return readBoundWindow()
            }catch(e:IllegalStateException){
                if(e !is SkyChanged && e !is SkyEmptyWindow && e.message !in transientWindowErrors)throw e
                if(attempt==6 || SystemClock.elapsedRealtime()-start>=3000L){
                    if(e is SkyEmptyWindow)throw SkyPause(if(config.controlsOnly)
                        "此页没有可读取的控件，请切换页面或在 phone-use 设置中检查窗口视觉兜底与屏幕共享"
                        else "当前模型无法读取图片，此页没有可读控件，请切换页面")
                    throw e
                }
            }
            delay(minOf(65L shl attempt,500L))
            withTimeout(1800){bind()}
        }
        error("窗口未稳定")
    }
    private suspend fun readBoundWindow():SkyFrame {
        val selected=checkNotNull(app)
        checkPolicy(SkyTool.Observe)
        val start=SystemClock.elapsedRealtime()
        val frame=JSONObject(api.skyObserve(selected.pkg,selected.uid,window))
        check(frame.getInt("w")==screen.x && frame.getInt("h")==screen.y){"当前窗口与操作屏幕尺寸不一致，请退出分屏或小窗"}
        timing(if(frame.optBoolean("live"))"tree-live" else "tree-dump",start)
        val captureStart=SystemClock.elapsedRealtime()
        val raw=frame.getString("controls")
        val top=frame.getInt("appTop")
        val bottom=frame.getInt("keyboardTop")
        val area=SkyArea(frame.optInt("appLeft",0),top,frame.optInt("appRight",480),bottom)
        val fallback=!raw.startsWith("Popup\n") && route.controlsOnly && visual!=null && !route.windowImagesRejected &&
            (windowCapture || "Input [" !in raw) && "Focused editable field" !in raw && !frame.optBoolean("editor") &&
            (windowCapture || "Web content" !in raw && (window==visualWindow || SkyVisual.sparse(raw)))
        val image=when {
            !route.controlsOnly->checkNotNull(capture).jpeg(overlay,area)
            fallback->visual.jpeg(selected.pkg,selected.uid,window,raw,top,bottom,api !is AccessibilityInput).orEmpty().also {
                timing(if(it.isBlank())"window-unavailable" else "window-image",captureStart)
            }
            else->""
        }
        guard()
        timing("capture-and-guard",captureStart)
        val controls="Foreground package: "+selected.pkg+"\n"+
            (if(area==SkyArea())"" else "Visible app bounds [${area.left},${area.top},${area.right},${area.bottom})\n")+
            (if(frame.optBoolean("editor"))"Focused editable field\n" else "")+frame.getString("controls")
        if(image.isEmpty() && !hasPhoneControls(raw))throw SkyEmptyWindow()
        return SkyFrame(frame.getString("frame"),image,controls,image.isEmpty(),fallback && image.isNotEmpty(),windowKey=window,ime=frame.optBoolean("ime"),area=area)
    }
    override suspend fun apply(action:SkyAction) {
        if(action.op==SkyTool.OpenApp){
            check(!config.readOnly)
            val destination=apps.resolveApp(action.text) ?: throw SkyUnsent()
            guard()
            if(trace)Log.d("SkyTiming","dispatch-open")
            openApp(destination)
            return
        }
        if(changed)throw SkyChanged()
        val points=action.coordinates
        val op=when(action.op){
            SkyTool.Tap->1
            SkyTool.Swipe->2
            SkyTool.Type->3
            SkyTool.Back->4
            else->error("无效动作")
        }
        guard()
        currentCoroutineContext().ensureActive()
        checkPolicy(action.op)
        val start=SystemClock.elapsedRealtime()
        if(trace)Log.d("SkyTiming","dispatch-$op")
        try {
            val approved=approvedPoint
            approvedPoint=null
            if(approved!=null && approved.first==action && approved.second.id==action.frame &&
                api is AccessibilityInput && visual!=null && op==1){
                api.visualTap(action.frame,points.getValue("x"),points.getValue("y"),approved.second.jpeg,visual)
            }else api.skyAct(action.frame,op,points["x"] ?: 0,points["y"] ?: 0,
                points["endX"] ?: 0,points["endY"] ?: 0,action.text)
        }catch(e:IllegalStateException){
            // Only the pre-dispatch digest mismatch guarantees that no input was sent.
            if(e.message==skyStaleFrame){
                timing("stale-before-input",start)
                throw SkyChanged()
            }
            throw e
        }
        if(op==3 && !config.accessibility)delay(210)
        afterInput=true
        timing("act-and-settle",start)
        // The bridge waits for a target UI event or its bounded settling interval.
        currentCoroutineContext().ensureActive()
    }
}

private const val unsentHint="The previous input was NOT dispatched. Use current visible app bounds, avoid the keyboard, and locate the target again by label. Scroll or use another visible route if needed."

// Out-of-window model proposals are normal planning misses. Only an explicitly
// unsent platform result can take this route. Never catch a denial or an unknown outcome.
private suspend fun SkydiveTurn.dispatchProposal(call:SkyCall,action:SkyAction,frame:SkyFrame,
    approve:suspend (SkyPrompt)->Boolean):SkyReceipt? {
    if(!action.fits(frame.area))return null
    return try {execute(call.id,call.name,call.args,approve)}catch(_:SkyUnsent){null}
}

private suspend fun deviceConversation(port:DevicePort,run:SkyProgress):String {
    val taskStart=SystemClock.elapsedRealtime()
    val task=run.task
    val config=port.config
    val route=port.route
    val turn=SkydiveTurn(port,SystemClock::elapsedRealtime)
    val watch=turn.tools.size==1
    val policy=if(watch)"Describe the supplied screen. No actions are permitted." else
        "Available actions: "+turn.tools.sorted().joinToString()+". Use only one function call per response."
    val boundary=if(!watch)"Open or switch apps when needed with skydive_open_app(frame,text). Use an exact app label or package. Verify the current foreground each time."
        else "Stay in this foreground window."
    val planApps=if(!watch)port.appHints(task) else emptyList()
    val hints=planApps.joinToString {it.pkg}
    val direct=config.plans && !watch && config.accessibility && config.controlsOnly && port.explicit
    val localGoal=if(direct)SkyLocalGoal.parse(task,planApps,run) else null
    val requestedFields=SkyForm.required(task)
    val hasForm=requestedFields.isNotEmpty() || run.needsControls
    fun formTarget()=direct && hasForm && port.target==planApps.lastOrNull()?.pkg &&
        run.remaining(planApps,port.target).isEmpty()
    fun missingApps()=if(planApps.size>1 && (SkyBrowse.canNavigate(task) || hasForm))run.remaining(planApps,port.target) else emptyList()
    val links=if(config.accessibility && config.controlsOnly && port.explicit)SkyPlan.namedLinks(task) else emptyList()
    fun planning()=(planApps.size>1 || SkyPlan.isSearch(task) || links.isNotEmpty() ||
        config.accessibility && SkyBrowse.browsing(task)) && config.plans && !watch && !run.planned && !run.checking && run.steps==0
    fun goal()=task+run.previousScreens()
    val literalKeys=if(config.virtual && direct && config.quickTap)SkyKeypad.literal(task) else null
    fun keypad(frame:SkyFrame)=config.quickTap && !watch && !config.accessibility && !run.keypadSent &&
        SkyKeypad.available(port.target,frame)
    fun keypadHint(frame:SkyFrame)=if(keypad(frame))
        """The calculator input is already zero. A smaller formula above it is history; never try to clear history. For a requested simple integer calculation, return ONLY this JSON object, without using any tool calls: {"status":"keypad","frame":"current frame ID","keys":"integer expression ending in ="} Use only digits, + - × ÷ and a final =, up to 18 characters. Results will be observed separately. For other tasks use the normal tool protocol. """
        else ""
    var proposedResult=false
    fun startHistory(frame:SkyFrame):JSONArray {
        run.checkSection(port.target,frame)
        if(formTarget() && run.formReady(frame) && SkyDraft.requested(task) &&
            config.engine==ModelEngine.Native && !route.live)return run.reviewHistory(frame)
        if(direct && frame.windowImage && config.engine==ModelEngine.Native && !route.live &&
            (missingApps().isNotEmpty() || localGoal?.sources?.any {it.pkg==port.target}==true) && run.reading.pending(port.target))return run.reading.request(task,frame)
        if(!watch && config.plans && config.accessibility && config.controlsOnly && !route.live &&
            config.engine==ModelEngine.Native && port.explicit && SkyBrowse.canNavigate(task) &&
            port.target !in run.routedApps && !run.inspectedTab && planApps.any {it.pkg==port.target} &&
            (run.steps==0 && planApps.size==1 || run.covered(planApps,port.target))){
            SkyBrowse.sections(frame)?.let {return it.request(task,port.target,frame.id)}
        }
        // Ask for a tool-free assessment after the requested route. An
        // incomplete assessment can still be followed by further safe work.
        val assess=run.inspectedTab || formTarget() && run.formReady(frame) ||
            config.virtual && run.keypadComplete && run.remaining(planApps,port.target).isEmpty() ||
            (frame.windowImage || run.listResolved) && missingApps().isEmpty() || run.planned && (SkyBrowse.untilEnd(task) && SkyBrowse.atEnd(frame) ||
            run.covered(planApps,port.target) && SkyBrowse.canNavigate(task))
        if((run.linksComplete || assess) &&
            !proposedResult && config.engine==ModelEngine.Native && !route.live){
            proposedResult=true
            return run.reviewHistory(frame)
        }
        val instructions=if(frame.controlsOnly)
            "Only Android control labels and bounds are available. Use visible controls only. Never guess coordinates or visual details. $skyFrameInstructions"
            else "Use the supplied Android screenshot and frame ID directly. $skyFrameInstructions"
        val planOnly=planning() && !frame.windowImage && !formTarget() && config.engine==ModelEngine.Native && !route.live
        if(planOnly)return skyPlanRequest(task,frame,planApps)
        val system=msg("system","$instructions $policy $boundary"+SkyForm.hint+
            " If the goal requires several apps, finish reading the needed values in this one before opening the next one. Earlier observations are usable as data. Never reopen a completed source just to check it again. "+
            " Type ordinary Chinese or ASCII directly via skydive_type, including Chinese searches. Never type secrets. Never interact with account, payment, security or system settings."+
            " Do not send messages, post, delete data, submit forms or change permissions."+
            " Native tab labels refer to navigation controls. Use them to inspect the requested section. An inactive tab label is never proof of its contents. When reporting values, quote an actual result value as evidence. Prefer a direct tool call without narration. "+(if(hints.isEmpty())"" else "Launcher package IDs for this task: $hints. ")+keypadHint(frame)+
            (if(missingApps().isEmpty())"" else "Still to visit: ${missingApps().joinToString()}. ")+run.instructions()+(if(planning())SkyPlan.hint else ""))
        return JSONArray().put(system).put(skyInitialRequest(goal(),frame))
    }
    val quick=if(config.quickTap && !watch)SkyQuickTap.parse(task) else null
    check(quick!=null || config.endpoint.isNotBlank() && config.chatModel!=offlineModel && config.chatModel.isNotBlank()){"请配置模型服务，当前仅支持快捷点击"}
    suspend fun connect()=route.request(false){
        if(route.live && runCatching {skyRealtimeUrl(config.endpoint,config.model)}.isFailure)
            throw SkyRealtimeUnavailable()
        config.clientFactory?.invoke(route.live) ?: skyClient(port.context,config.engine,config.endpoint,
            if(route.live)config.model else config.chatModel,config.key,config.lowEffort,route.live,port.handoff?.reportUsage)
    }
    // Overlap the TLS upgrade with the first observation. No screen data goes out until guard().
    var client=if(route.live && quick==null)connect() else null
    run.routeNotice=route.notice
    var serial=0
    var canvasAction:SkyAction?=null
    suspend fun approve(prompt:SkyPrompt,verifiedLocal:Boolean=false):Boolean {
        // Model proposals were validated before turn.execute. Local plans
        // use the same protections here, before any prompt or dispatch.
        if(verifiedLocal)run.before(prompt.action,prompt.frame)
        port.present(prompt)
        // Only exact user taps and the validated navigation/search plan may
        // skip the accessibility sheet. Free-form model actions still need approval.
        if(!config.accessibility)return true
        if(config.controlsOnly && port.explicit){
            if(verifiedLocal && prompt.action==canvasAction){
                // Only the locally resolved, twice inspected point qualifies.
                // A model-proposed coordinate can never acquire this approval.
                port.guard()
                if(!config.canvasClick && !port.approve(prompt))return false
                port.confirmPoint(prompt)
                return true
            }
            if(verifiedLocal)return true
            val action=prompt.action
            if(formTarget() && SkyForm.allows(task,prompt.frame,action))return true
            if(requestedFields.isNotEmpty() && action.op==SkyTool.Type && "Input [" in prompt.frame.controls)
                throw SkyPause("未能确认目标字段或内容，已保留现有输入")
            if(config.plans && action.op==SkyTool.Swipe && SkyBrowse.browsing(task) &&
                SkyBrowse.verticalSwipe(prompt.frame,action.coordinates))return true
            if(action.op==SkyTool.OpenApp && planApps.resolveApp(action.text)!=null)return true
            if(action.op==SkyTool.Tap){
                val x=action.coordinates.getValue("x")
                val y=action.coordinates.getValue("y")
                val label=SkyDeviceRules.buttonAt(prompt.frame.controls,x,y)
                if(config.plans && SkyBrowse.hitsTab(prompt.frame,task,x,y))return true
                if(links.isNotEmpty() && run.nextLink?.let {SkyPlan.hitsLink(prompt.frame,it,task,x,y)}==true)return true
                if(label!=null && SkyPlan.navigationTap(prompt.frame,label)!=null){
                    val key=SkyPlan.navigationKey(label)
                    if(key=="search" || key=="find"){
                        if(config.plans && SkyBrowse.searchIntent(task))return true
                    }else if(task.contains(key,true))return true
                }
            }
        }
        if(port.changed)throw SkyChanged()
        // Opening the approval sheet changes the projection. Revalidate the window
        // and semantic controls after confirmation instead of sampling the sheet.
        port.pause()
        return port.approve(prompt).also {if(it)port.confirmPoint(prompt)}
    }
    suspend fun observe()=turn.execute("local-${++serial}",SkyTool.Observe.wire,JSONObject()){error("观察不应执行输入")}.frame
    try {
        if(config.plans && port.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)Log.d("SkyTiming","task-start")
        var frame=observe()
        if(quick!=null){
            val original=port.target
            while(run.steps<quick.count){
                check(port.target==original){"已切换应用，停止连续点击"}
                // Starting-window animations can move a button. Re-read only
                // when no input was dispatched, never after an ambiguous result.
                for(attempt in 0..2){
                    val args=quick.resolve(frame)
                    if(args!=null)try {
                        val receipt=turn.execute("quick-${++serial}",SkyTool.Tap.wire,args){
                            approve(it,verifiedLocal=true)
                        }
                        run.record(SkyTool.Tap.parse(args),frame,receipt.frame,original)
                        frame=receipt.frame
                        if(run.steps<quick.count && receipt.changed!=true)throw SkyPause("画面未变化，未重复点击")
                        break
                    }catch(e:SkyChanged){if(!config.controlsOnly || attempt==2)throw e}
                    catch(e:SkyUnsent){if(attempt==2)throw e}
                    if(!config.controlsOnly || attempt==2)throw SkyPause("未找到唯一且可操作的同名按钮")
                    delay(120L*(attempt+1))
                    frame=observe()
                    check(port.target==original)
                }
                port.progress(run,"核对点击结果")
            }
            check(port.target==original)
            return "已向「${quick.label}」发送 ${quick.count} 次点击 · 已逐步复查，业务结果请核对画面"
        }
        suspend fun localAction(op:SkyTool,args:JSONObject,planTap:Boolean=false):Boolean {
            val original=port.target
            val receipt=turn.execute("step-${++serial}",op.wire,args){approve(it,verifiedLocal=true)}
            run.record(op.parse(args),frame,receipt.frame,original,planTap)
            frame=receipt.frame
            return receipt.changed==true && (if(op==SkyTool.OpenApp)port.target==args.getString("text") else port.target==original)
        }
        suspend fun enterKeys(keys:String){
            val original=port.target
            run.keypadSent=true
            for(key in keys){
                if(port.target!=original)throw SkyPause("已离开计算器，停止输入")
                val args=SkyQuickTap(key.toString(),1).resolve(frame) ?: throw SkyPause("按键已变化，停止输入")
                if(!localAction(SkyTool.Tap,args))throw SkyPause("算式输入未确认，请检查当前画面")
            }
            run.keypadCompleted(keys)
            proposedResult=false
        }
        suspend fun executePlan(produce:suspend (suspend (SkyStep)->Boolean)->Boolean){
            run.planned=true
            run.planSummary="Invalid plan, no steps dispatched"
            val start=SystemClock.elapsedRealtime()
            var expected=port.target
            var index=0
            val complete=produce step@{step->
                port.guard()
                if(index==0 && port.changed)throw SkyChanged()
                currentCoroutineContext().ensureActive()
                run.planSummary="Stopped before step ${index+1}"
                if(port.target!=expected)throw SkySwitch()
                port.progress(run,"本地核验 ${index+1}")
                suspend fun ready():Boolean {
                    if(port.changed)frame=observe()
                    if(port.target!=expected)throw SkySwitch()
                    return when(step.op){
                        "link"->step.value in links && step.value==run.nextLink && SkyPlan.linkTap(frame,step.value,task)!=null
                        "tap"->SkyPlan.navigationTap(frame,step.value)!=null ||
                            SkyPlan.navigationKey(step.value)=="search" && SkyBrowse.readyForSearch(frame)
                        "tab"->config.accessibility && port.explicit && SkyBrowse.tab(frame,step.value,task)!=null
                        "scroll"->config.accessibility && SkyBrowse.scroll(frame,step.value)!=null
                        "type"->SkyBrowse.readyForSearch(frame)
                        "see"->SkyPlan.evidence(frame,step.value)!=null
                        "calc"->keypad(frame)
                        "open"->true
                        else->false
                    }
                }
                // Wait for asynchronous suggestions locally rather than sending the
                // empty loading screen back to the model. Never replay input.
                var matches=ready()
                val waits=when {
                    step.op=="see" && index>0 && run.steps>0 && frame.controls.contains("Focused search field") && task.contains(step.value,true)->listOf(180L,350L,650L,1000L,1500L,1800L)
                    step.op=="link"->listOf(160L,340L,680L,1200L,1800L)
                    step.op=="tap" || step.op=="type"->listOf(120L,260L,480L,800L)
                    else->listOf(180L,320L)
                }
                for(wait in waits){
                    if(matches)break
                    port.awaitChange(wait)
                    frame=observe()
                    matches=ready()
                }
                if(!matches)return@step false
                port.timing("plan-$index-${step.op}",start)
                val args=JSONObject().put("frame",frame.id)
                run.planSummary="Attempted step ${index+1} (${step.op}); do not repeat it"
                when(step.op){
                    "link"->{
                        suspend fun openLink():Boolean {
                            val target=SkyPlan.linkTap(frame,step.value,task) ?: return false
                            return localAction(SkyTool.Tap,target,planTap=true)
                        }
                        // A closing keyboard can resize the viewport between
                        // matching and preflight. Only retry a known unsent tap.
                        val opened=try {openLink()}catch(_:SkyChanged){
                            delay(180)
                            frame=observe()
                            ready() && openLink()
                        }
                        if(!opened)return@step false
                    }
                    "tab"->{
                        val points=SkyBrowse.tab(frame,step.value,task) ?: return@step false
                        if(!localAction(SkyTool.Tap,points,planTap=true))return@step false
                    }
                    "scroll"->{
                        suspend fun move():Boolean {
                            val points=SkyBrowse.scroll(frame,step.value) ?: return false
                            return localAction(SkyTool.Swipe,points)
                        }
                        // Only an unsent ticket can be re-resolved. Inspect
                        // departed rows before moving past a refreshed page.
                        val moved=try {move()}catch(_:SkyChanged){
                            val prior=frame
                            delay(90)
                            frame=observe()
                            if(port.target!=expected)throw SkySwitch()
                            if(!SkyBrowse.sameListContent(prior,frame))return@step false
                            ready() && move()
                        }
                        if(!moved)return@step false
                    }
                    "tap"->{
                        if(SkyPlan.navigationKey(step.value)!="search" || !SkyBrowse.readyForSearch(frame)){
                            if(!localAction(SkyTool.Tap,SkyPlan.navigationTap(frame,step.value) ?: return@step false,planTap=true))return@step false
                        }
                    }
                    "type"->{
                        // SkyChanged here means an expired pre-dispatch ticket.
                        // Other failures can be ambiguous and must stop the plan.
                        try {localAction(SkyTool.Type,args.put("text",step.value))}
                        catch(_:SkyChanged){
                            delay(150)
                            frame=observe()
                            if(!ready())return@step false
                            localAction(SkyTool.Type,args.put("frame",frame.id))
                        }
                    }
                    "see"->SkyBrowse.matches(frame,step.value).forEach {run.remember(expected,it)}
                    "open"->{
                        expected=planApps.resolveApp(step.value)?.pkg ?: return@step false
                        if(!localAction(SkyTool.OpenApp,args.put("text",expected)))return@step false
                    }
                    "calc"->{
                        val keys=SkyKeypad.plan(args.put("status","keypad").put("keys",step.value).toString(),frame,port.target) ?: return@step false
                        enterKeys(keys)
                    }
                }
                index++
                run.planSummary="Completed $index steps"
                true
            }
            if(!complete){
                run.planSummary+=". Plan interrupted, recheck the new screen."
                frame=observe()
            }
            port.timing("local-plan",start)
        }
        if(direct && planning() && planApps.firstOrNull()?.pkg==port.target){
            SkyListScan.forTask(task,frame)?.let {scan->
                executePlan {dispatch->
                    scan.run(current={frame},forward={dispatch(SkyStep("scroll","down"))},
                        refresh={ms->port.awaitChange(ms);frame=observe()},
                        remember={run.rememberListMatch(port.target,it)}).also {run.listResolved=it}
                }
            }
        }
        // An unambiguous user-specified path needs no speculative model
        // plan. Each destination is still resolved against its own fresh page.
        if(planning() && !route.live && links.isNotEmpty() && planApps.size==1){
            SkyPlan.webSteps(frame,task)?.let {steps->
                executePlan {dispatch->steps.all {dispatch(it)}}
            }
        }
        var history=startHistory(frame)
        var settlingPicker=0
        var hideAttempts=0
        var panels=0
        var observedAt=SystemClock.elapsedRealtime()
        // Keep the local action loop in its own coroutine state machine. A full
        // re-read always precedes the next model proposal or completion check.
        suspend fun advanceLocal():String? {
            while(true){
                // The last explicitly requested app must have a complete, empty keypad.
                // Resolve each key against fresh bounds and require a change after each tap.
                if(literalKeys!=null && !run.keypadSent && port.target==planApps.lastOrNull()?.pkg &&
                    SkyKeypad.available(port.target,frame) && literalKeys.all {SkyQuickTap(it.toString(),1).resolve(frame)!=null}){
                    port.progress(run,"逐键核对算式")
                    enterKeys(literalKeys)
                    history=startHistory(frame)
                    observedAt=SystemClock.elapsedRealtime()
                    continue
                }
                if(localGoal!=null){
                    val pkg=port.target
                    val reads=localGoal.sources.any {it.pkg==pkg}
                    if(reads && pkg !in run.numbers){
                        val n=run.reading.verifiedNumbers()[pkg] ?: SkyLocalGoal.number(frame)
                        if(n!=null){
                            val checked=observe()
                            val stable=if(frame.windowImage)SkyVisualStability.sameScene(frame,checked)
                                else checked.windowKey==frame.windowKey && n==SkyLocalGoal.number(checked)
                            if(!stable)throw SkyChanged()
                            frame=checked
                            run.numbers[pkg]=n
                            run.remember(pkg,n)
                            history=startHistory(frame)
                        }
                    }
                    if((!reads || pkg in run.numbers) && localGoal.drawing==pkg && run.mark==null){
                        if(run.canvasSent)throw SkyPause("标记已发出，不能确认结果，未重复点击")
                        val first=SkyCanvas.locate(task,frame)
                        if(first!=null){
                            val fresh=observe()
                            val point=SkyCanvas.locate(task,fresh)
                            if(point==null || first.x!=point.x || first.y!=point.y ||
                                !SkyVisualStability.sameTarget(frame,fresh,first.x,first.y))throw SkyChanged()
                            val args=JSONObject().put("frame",fresh.id).put("x",point.x).put("y",point.y)
                            frame=fresh
                            canvasAction=SkyTool.Tap.parse(args)
                            port.progress(run,"核对画布落点")
                            run.canvasSent=true
                            try {localAction(SkyTool.Tap,args)}
                            catch(e:SkyChanged){run.canvasSent=false;throw e}
                            finally {canvasAction=null}
                            if(!SkyCanvas.verified(fresh,frame,point)){
                                port.awaitChange(320)
                                frame=observe()
                                if(!SkyCanvas.verified(fresh,frame,point))throw SkyPause("标记未能回读，未重复点击")
                            }
                            run.mark="已核对${point.label}的落点"
                            history=startHistory(frame)
                        }
                    }
                    val ready=(!reads || pkg in run.numbers) && (localGoal.drawing!=pkg || run.mark!=null)
                    if(ready && pkg!=localGoal.destination?.pkg){
                        val next=planApps.getOrNull(planApps.indexOfFirst {it.pkg==pkg}+1)
                        if(next!=null){
                            localAction(SkyTool.OpenApp,JSONObject().put("text",next.pkg).put("frame",frame.id))
                            history=startHistory(frame)
                            observedAt=SystemClock.elapsedRealtime()
                            continue
                        }
                    }
                    if(ready && (localGoal.destination==null || formTarget() && run.formReady(frame) && run.draftEntries.isNotEmpty())){
                        val result=localGoal.result(run.numbers,run.mark,run)
                        if(result!=null){
                            val final=observe()
                            if(final.windowKey!=frame.windowKey || final.controls!=frame.controls ||
                                frame.windowImage && !SkyVisualStability.sameScene(frame,final))throw SkyChanged()
                            run.leaveDraft=localGoal.destination!=null
                            port.timing("verified",taskStart)
                            return "已核验 · "+result+"\n"+run.label
                        }
                    }
                }
                // The last explicitly named app is the only possible destination
                // for literal assignments. Resolve every field after layout/IME shifts.
                if(formTarget() && !run.checking && !run.formReady(frame)){
                    val atDialog="\nPopup\n" in frame.controls || run.picker?.inPicker(frame)==true
                    val entry=if(atDialog || run.choice.pending)null else SkyDraft.open(task,frame)
                    val text=if(atDialog || run.choice.pending)null else SkyForm.next(task,frame)
                    val hide=entry==null && !atDialog && !run.choice.pending && frame.ime && run.needsControls &&
                        (text==null || SkyForm.matches(task,frame)) && "Input [" in frame.controls
                    // Only dismiss the IME when it actually occludes fields. Never
                    // dispatch Back on a picker, a missing keyboard or a changed form.
                    val control=if(entry==null && text==null && !hide){
                        val time=if(!run.choice.pending)run.picker?.next(frame) else null
                        val choose=if(time==null)run.choice.next(frame) else null
                        val pane=SkyBrowse.region(frame)
                        val seek=!atDialog && run.choice.required && !run.choice.pending && panels<5 && pane!=null && !pane.list &&
                            SkyForm.verified(frame).isNotEmpty() && !frame.ime
                        val direction=when {
                            !seek->null
                            run.choice.matches(frame) && !run.formReady(frame)->"up"
                            !run.choice.matches(frame)->"down"
                            else->null
                        }
                        time ?: choose ?: direction?.let {SkyBrowse.scroll(frame,it)}?.let {SkyTool.Swipe.parse(it)}
                    }else null
                    val field=entry ?: text ?: control ?: if(hide && hideAttempts<2)
                        SkyAction(SkyTool.Back,frame.id,emptyMap(),"") else null
                    if(field==null && run.needsControls && (atDialog || run.choice.pending)){
                        // The popup can publish its window before the option list,
                        // input chips or selected value. Re-observe, never re-tap.
                        if(settlingPicker++>=3)throw SkyPause("选择器尚未确认目标值，已保留当前页面")
                        delay(80L*settlingPicker)
                        frame=observe()
                        history=startHistory(frame)
                        continue
                    }
                    settlingPicker=0

                    if(field!=null && (entry==null || run.draftEntries.add(field.coordinates))){
                        val args=JSONObject(field.coordinates).put("frame",frame.id)
                        if(field.op==SkyTool.Type)args.put("text",field.text)
                        val before=frame
                        port.progress(run,when{entry!=null->"打开草稿";control!=null->"核对选择项";else->"核对表单"})
                        val sent=try {localAction(field.op,args)}catch(e:SkyChanged){
                            if(entry!=null)run.draftEntries.remove(field.coordinates)
                            delay(run.retryDelay(false))
                            frame=observe()
                            history=startHistory(frame)
                            continue
                        }
                        if(field.op==SkyTool.Back){
                            hideAttempts++
                            if(frame.ime){delay(260);frame=observe()}
                        }
                        if(field.op==SkyTool.Swipe){
                            panels++
                            if(run.choice.matches(before))run.chosenWindow=before.windowKey
                        }
                        if(control!=null){
                            run.choice.sent(control)
                            if(!run.choice.pending)run.picker?.record(control,before)
                        }
                        if(!sent || "(unconfirmed)" in frame.controls){
                            port.awaitChange(250)
                            frame=observe()
                            if("(unconfirmed)" in frame.controls)throw SkyPause("输入已发出，尚未核对字段内容，请查看表单")
                        }
                        if(run.formReady(frame))proposedResult=false
                        history=startHistory(frame)
                        observedAt=SystemClock.elapsedRealtime()
                        continue
                    }
                }
                if(formTarget() && run.formReady(frame)){
                    run.leaveDraft=true
                    val target=planApps.singleOrNull()
                    if(target!=null && run.draftEntries.isNotEmpty() && SkyForm.justDraft(task,target.aliases+listOf(target.label,target.pkg))){
                        val confirmed=observe()
                        if(confirmed.controls==frame.controls && run.formReady(confirmed)){
                            port.timing("verified",taskStart)
                            return "已核验 · 已在 ${target.label} 填好草稿，保留在编辑页，未提交。\n已回读 · "+
                                SkyForm.verified(confirmed).joinToString("、")+"\n"+run.label
                        }
                        delay(run.retryDelay(false))
                        frame=confirmed
                        history=startHistory(frame)
                        continue
                    }
                }
                return null
            }
        }
        suspend fun driveModel():String {
            while(true){
                advanceLocal()?.let {return it}
                run.request()
                turn.checkLive()
                port.progress(run,if(run.checking)"核验完成条件" else "执行中")
                val requestStart=SystemClock.elapsedRealtime()
                val scoped=port.parent?.scope(history) ?: history
                val review=history.getJSONObject(0).optBoolean("aideReviewOnly")
                val routing=history.getJSONObject(0).optBoolean("aideSectionOnly")
                val answer=try {
                    val engine=client ?: connect().also {client=it}
                    if(history.getJSONObject(0).optBoolean("aidePlanOnly")){
                        port.guard()
                        executePlan {dispatch->
                            streamSkyPlan(frame.id,task,port.target,planApps,config.quickTap,config.streamPlans,
                                request={publish->
                                    engine.next(scoped,turn.tools,publish).also {port.timing("plan-response-end",requestStart)}
                                },watch={
                                    port.guard()
                                    if(run.steps==0 && port.changed)throw SkyChanged()
                                },dispatch=dispatch)
                        }
                        history=startHistory(frame)
                        observedAt=SystemClock.elapsedRealtime()
                        continue
                    }
                    port.guarded {
                        // Structured completion proposals remain private until verified.
                        route.request(!frame.controlsOnly){
                            engine.next(scoped,turn.tools){}
                        }
                    }
                }catch(e:TimeoutCancellationException){
                    currentCoroutineContext().ensureActive()
                    throw SkyRetry()
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(skyTransient(e))throw SkyRetry()
                    throw e
                }
                port.timing("model-and-guards",requestStart)
                if(history.getJSONObject(0).optBoolean("aideReading")){
                    val reply=if(answer.optString("role")=="assistant" && (answer.optJSONArray("tool_calls")?.length() ?: 0)==0)
                        answer.optString("content") else ""
                    val pkg=port.target
                    val value=run.reading.read(pkg,reply,frame)
                    if(value!=null)run.remember(pkg,value)
                    if(run.reading.needsNumber && !run.reading.pending(pkg) && !run.reading.hasNumber && value==null)
                        throw SkyPause("画面读数不一致，已保留此前结果，请核对当前窗口")
                    frame=observe()
                    if(pkg!=port.target)throw SkySwitch()
                    history=startHistory(frame)
                    observedAt=SystemClock.elapsedRealtime()
                    continue
                }
                if(routing){
                    val sections=checkNotNull(SkyBrowse.sections(frame))
                    val section=if(answer.optString("role")=="assistant" && answer.isNull("tool_calls"))
                        sections.choice(answer.optString("content"),frame.id) else null
                    val pkg=port.target
                    if(port.changed)frame=observe()
                    if(port.target!=pkg)throw SkySwitch()
                    run.routedApps+=pkg
                    if(section!=null){
                        run.expectSection(pkg,section)
                        if(SkyBrowse.sections(frame)?.active!=section){
                            val point=SkyBrowse.tab(frame,section,task)
                            if(point!=null){
                                localAction(SkyTool.Tap,point,planTap=true)
                                if(SkyBrowse.sections(frame)?.active!=section){
                                    port.awaitChange(240L)
                                    frame=observe()
                                }
                            }
                        }
                    }
                    history=startHistory(frame)
                    observedAt=SystemClock.elapsedRealtime()
                    continue
                }
                expireSkyFrame(history,goal())
                // Recover only before dispatch. Never convert a denied approval or
                // an ambiguous result of a real action into a replay.
                val call=try {
                    val proposal=if(review)null else skyCall(answer,turn.tools)
                    if(proposal!=null){
                        val action=SkyTool.entries.single {it.wire==proposal.name}.parse(proposal.args)
                        require(action.op==SkyTool.Observe || action.frame==frame.id)
                        if(config.accessibility && action.op==SkyTool.Tap && "\nWeb content\n" in frame.controls){
                            require(SkyDeviceRules.buttonAt(frame.controls,action.coordinates.getValue("x"),action.coordinates.getValue("y"))!=null)
                        }
                        if(action.op==SkyTool.OpenApp && run.repeatedOpen(port.target,planApps.resolveApp(action.text)?.pkg ?: action.text)){
                            if(config.virtual && run.covered(planApps,port.target) && config.engine==ModelEngine.Native && !route.live){
                                // Do a read-only check instead of looping between apps.
                                frame=observe()
                                history=run.reviewHistory(frame)
                                observedAt=SystemClock.elapsedRealtime()
                                continue
                            }
                            throw SkyPause("已经读过目标应用，请先核对已有内容")
                        }
                        if(action.op==SkyTool.Swipe && SkyBrowse.atEnd(frame) &&
                            action.coordinates.getValue("endY")<action.coordinates.getValue("y") && SkyBrowse.untilEnd(task))
                            throw SkyPause("当前列表已到底，请核验已读取的内容")
                        run.before(action,frame)
                    }
                    proposal
                }catch(e:Exception){
                    if(e !is IllegalArgumentException && e !is org.json.JSONException && e !is SkyPause)throw e
                    if(run.inspectedTab || run.covered(planApps,port.target))proposedResult=false
                    val wait=run.correctProposal()
                    if(frame.controlsOnly)port.requestVisual()
                    port.progress(run,"重新规划下一步")
                    if(client is CodexAgent){client?.close();client=null}
                    delay(wait)
                    frame=observe()
                    history=startHistory(frame)
                    observedAt=SystemClock.elapsedRealtime()
                    continue
                }
                if(call==null){
                    // An independent review may only return text, never dispatch input.
                    val unexpected=review && (answer.optString("role")!="assistant" || (answer.optJSONArray("tool_calls")?.length() ?: 0)>0)
                    val reply=if(unexpected)"" else (answer.opt("content") as? String).orEmpty()
                    val steps=if(planning())SkyPlan.parse(reply,frame,task,port.target,planApps,config.quickTap) else null
                    val keys=if(!review && keypad(frame))SkyKeypad.plan(reply,frame,port.target) else null
                    if(steps!=null || keys!=null){
                        if(client is CodexAgent){client?.close();client=null}
                        if(steps!=null)executePlan {dispatch->
                            steps.isNotEmpty() && steps.all {dispatch(it)}
                        } else enterKeys(checkNotNull(keys))
                        history=startHistory(frame)
                        observedAt=SystemClock.elapsedRealtime()
                        continue
                    }
                    run.checkSection(port.target,frame)
                    if(review && config.virtual && port.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0){
                        val report=runCatching {JSONObject(reply)}.getOrNull()
                        val exact=report?.optString("evidence").orEmpty()
                        val matched=exact.isNotBlank() && frame.controls.lineSequence().any {it.substringAfter("] ","")==exact}
                        Log.d("SkyQA","review done="+(report?.optString("status")=="done")+" ticket="+(report?.optString("frame")==frame.id)+" exact="+matched)
                    }
                    val result=run.verdict(reply,frame,missingApps(),(localGoal?.drawing==null || run.mark!=null) &&
                        (!direct || !hasForm || port.target==planApps.lastOrNull()?.pkg && run.formReady(frame)))
                    if(result!=null){
                        // Re-read immediately before reporting success. A stale proposal
                        // must never complete the handoff on behalf of another screen.
                        val final=observe()
                        if(final.controls==frame.controls && !port.changed && (!frame.windowImage || SkyVisualStability.sameScene(frame,final))){
                            port.timing("verified",taskStart)
                            return result
                        }
                        throw SkyChanged()
                    }
                    port.progress(run,"重新读屏核验")
                    if(frame.controlsOnly && run.recheckDelay>0)port.requestVisual()
                    delay(run.recheckDelay)
                    // Codex cannot accept a tool result once the ephemeral turn has ended.
                    if(client is CodexAgent){client?.close();client=null}
                    frame=observe()
                    history=if(run.checking && config.engine==ModelEngine.Native && !route.live)
                        run.reviewHistory(frame) else startHistory(frame)
                }else{
                    if(call.name!=SkyTool.Observe.wire && SystemClock.elapsedRealtime()-observedAt>55_000L)throw SkyChanged()
                    val original=port.target
                    val action=SkyTool.entries.single {it.wire==call.name}.parse(call.args)
                    if(run.leaveDraft && SkyDraft.requested(task) && action.op!=SkyTool.Observe)
                        throw SkyPause("已填好草稿，未提交，请核对其余结果")
                    val hadKeypad=keypad(frame)
                    val receipt=turn.dispatchProposal(call,action,frame){approve(it)}
                    if(receipt==null){
                        port.checkDevice()
                        if(client is CodexAgent){client?.close();client=null}
                        if(action.fits(frame.area) && frame.controlsOnly)port.requestVisual()
                        port.progress(run,"重新定位可操作区域")
                        delay(run.correctProposal(unsentHint))
                        frame=observe()
                        history=startHistory(frame)
                        observedAt=SystemClock.elapsedRealtime()
                        continue
                    }
                    run.record(action,frame,receipt.frame,original)
                    frame=receipt.frame
                    if(action.op in setOf(SkyTool.Tap,SkyTool.Swipe,SkyTool.Back))history.put(1,msg("user",goal()))
                    if(run.inspectedTab)proposedResult=false
                    if((run.linksComplete || run.inspectedTab) && !proposedResult || history.length()>=24 || action.op==SkyTool.OpenApp || (!hadKeypad && keypad(frame))){
                        // Roll the model context, retaining the goal, counters, recent
                        // dispatches and the newest validated frame, never previous JPEGs.
                        if(client is CodexAgent){client?.close();client=null}
                        history=startHistory(frame)
                    }else history.put(answer).put(receipt.toolResult(call.id))
                    if(action.op==SkyTool.Observe && receipt.changed!=true)delay(650)
                }
                observedAt=SystemClock.elapsedRealtime()
            }
        }
        return driveModel()
    } finally {
        port.pause()
        client?.close()
        turn.stop()
        runCatching {port.releaseTurn()}
    }
}

// Local speech onset or the first hypothesis stops the old task. Only an explicit
// send from the overlay can turn the final transcript into a new command.
private suspend fun listenForInterruption(port:DevicePort,panel:SkyOverlay):String {
    var heard=false
    fun pause(){
        if(!heard){
            heard=true
            panel.interruptSpeech()
        }
    }
    fun detect(text:String){if(text.isNotBlank())pause()}
    return port.config.speechSource(port.context,{panel.listening(true)},::pause,::detect).also(::detect)
}

// One input queue for speech and keyboard. Release the previous model connection and
// invalidate its one-use action before the editor or recognizer can take focus.
internal fun ToolReviewPolicy.allowsDirectPhone()=
    !invalid && mode==ReviewMode.Standard && (tools[phoneTool] ?: ToolRule.Default)==ToolRule.Default

// Rendezvous only: never enqueue input behind another action or a paused task.
private val releaseIdleScreen=SkyRequest("",fromChat=false)
private class SkyChatInbox(val config:SkyLaunch){
    val commands=Channel<SkyRequest>(Channel.RENDEZVOUS,onUndeliveredElement={
        it.handoff?.result?.complete("手机操作已停止")
    })
}
private suspend fun drivePhoneRound(port:DevicePort,run:SkyProgress):String {
    val local=port.config.quickTap && !port.config.readOnly && SkyQuickTap.parse(run.task)!=null
    var answer:String
    while(true){
        val attemptStart=SystemClock.elapsedRealtime()
        try {answer=deviceConversation(port,run);break}
        catch(e:SkyDowngrade){
            port.timing("fallback-${e.category}",attemptStart)
            port.checkDevice()
            if(port.route.controlsOnly && !port.config.controlsOnly)port.stopSharing()
            run.routeNotice=e.reason
            port.progress(run,"重新核验当前页面")
        }
        catch(e:SkyUnsent){
            port.checkDevice()
            if(local)throw SkyPause("未命中目标控件，已保留进度")
            port.requestVisual()
            port.progress(run,"控件未接收操作，重新定位")
            delay(run.correctProposal(unsentHint))
        }
        catch(e:SkyRetry){
            port.checkDevice()
            val wait=run.retryDelay(true)
            port.progress(run,"连接中断，正在重连")
            delay(wait)
        }
        catch(e:SkyChanged){
            port.checkDevice()
            port.progress(run,"画面有变化，重新观察")
            delay(run.retryDelay(false))
        }
    }

    return "助手 · "+answer
}

// The privileged session is foreground-service owned. A tool card owns control only
// for the duration of its own request. No overlay, global IME or main-display intent.
private suspend fun virtualDeviceSession(port:DevicePort,inbox:SkyChatInbox,initial:SkyRequest,
    stop:()->Unit,notify:(String)->Unit):Unit=coroutineScope {
    val display=checkNotNull(port.virtual)
    val timer=launch {
        while(isActive){
            delay(700)
            port.checkDevice()
            display.checkAccess()
            display.session?.let {control->
                if(control.floating.value && !Settings.canDrawOverlays(port.context))control.hideFloating()
            }
        }
    }
    var request=initial
    try {
        while(isActive){
            val transfer=checkNotNull(request.handoff)
            val parent=checkNotNull(transfer.parent)
            check(parent.binding==port.config.binding && transfer.card.isNotBlank())
            val cancelled=transfer.result.invokeOnCompletion {if(it is CancellationException)this@coroutineScope.cancel()}
            try {
                port.reset()
                port.handoff=transfer
                port.parent=parent
                port.checkDevice()
                val control=PhoneDisplaySession(transfer.card,display,this,stop,notify)
                control.attach()
                val answer=try {
                    val target=port.prepare(request)
                    val task=if(port.config.quickTap && target!=null)target.tapInstruction(request.task) else request.task
                    val run=SkyProgress(task,SystemClock::elapsedRealtime)
                    port.launchOnly(request.task)?.let {"助手 · "+it} ?: control.drive(run,port.api::skyInterrupt){
                        drivePhoneRound(port,run)
                    }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(port.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
                        Log.w("SkyQA","virtual task "+e.javaClass.simpleName+" at "+e.stackTrace.firstOrNull {it.className.startsWith(port.context.packageName)})
                    "本轮已停止 · "+skyFailure(e,"请检查副屏应用、授权与模型服务")
                }finally{
                    control.close()
                    port.api.skyInterrupt()
                }
                if(answer.startsWith("助手 · "))port.rememberTarget()
                transfer.result.complete(answer)
                if(!answer.startsWith("助手 · "))break
                notify("虚拟屏幕已就绪，等待同一对话的下一步")
            }finally {
                cancelled.dispose()
                if(!isActive)transfer.result.complete("本轮已停止")
            }
            // No preview is captured or sent between tasks. A short lease allows
            // follow-up tool calls to reuse the task instead of relaunching it.
            request=withTimeoutOrNull(60000){inbox.commands.receive()} ?: break
            if(request===releaseIdleScreen)break
        }
    }finally{
        timer.cancel()
        request.handoff?.result?.complete("手机操作已停止")
        inbox.commands.cancel()
    }
}

private suspend fun deviceSession(port:DevicePort,inbox:SkyChatInbox,initial:SkyRequest):Unit=coroutineScope {
    val panel=port.overlay
    var request=initial
    var saved:SkyProgress?=null
    var nextChat:SkyRequest?=null
    var cancellation:DisposableHandle?=null
    var overlayCall:PhoneOverlayCall?=null
    suspend fun complete(answer:String){
        val local=overlayCall
        if(local==null)request.handoff?.result?.complete(answer)
        else withContext(NonCancellable+Dispatchers.Main.immediate){
            local.finish(answer)
            overlayCall=null
        }
    }
    suspend fun accept(value:SkyRequest){
        cancellation?.dispose()
        val binding=port.config.binding
        request=value
        if(value.handoff==null && value.task.isNotBlank() && binding!=null){
            // This can also be the first request after a desktop launch. Start
            // the card even when Studio is not on screen, before any gesture.
            withContext(Dispatchers.Main.immediate){
                try {
                    val local=PhoneOverlayCall.start(this@coroutineScope,port.context,binding,value.task)
                    overlayCall=local
                    request=value.copy(handoff=local.transfer)
                }catch(e:IllegalStateException){
                    if(binding!=SkyBinding.current(port.context))throw e
                    panel.keepDraft(value.task,e.message ?: "请在对话中发起任务")
                    request=SkyRequest("",fromChat=false)
                }
            }
        }
        port.handoff=request.handoff
        val parent=request.handoff?.parent
        check(parent==null || parent.binding==binding){"当前对话已切换"}
        port.parent=parent ?: binding?.takeIf {request.task.isNotBlank()}?.parent(port.context)
        cancellation=request.handoff?.result?.invokeOnCompletion {cause->
            if(cause is CancellationException)this@coroutineScope.cancel()
        }
    }
    suspend fun awaitInput():SkyEntry?=withTimeout(skyIdleMs){
        select {
            panel.requests.onReceive {it}
            if(saved==null)inbox.commands.onReceive {value->nextChat=value;null}
        }
    }
    val timer=launch {while(isActive){delay(1200);port.checkDevice()}}
    try {
        accept(initial)
        while(isActive){
            port.checkDevice()
            val task=request.task
            val entry=if(task.isBlank()){
                panel.idle()
                awaitInput()
            }else{
                panel.task(task)
                var run=saved ?: SkyProgress(task,SystemClock::elapsedRealtime)
                var pause:String?=null
                val speech=if(port.config.voice && port.config.bargeIn)async(Dispatchers.Main.immediate){
                    try {
                        listenForInterruption(port,panel)
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){panel.reply("本机语音不可用，请点按打断");""}
                    catch(_:LinkageError){panel.reply("本机识别加载失败，请点按打断");""}
                    finally {panel.listening(false)}
                }else null
                val round=async {
                    try {
                        val researchApps=if(!port.config.readOnly && (ResearchGoal.onDevice(task) || ResearchGoal.matches(request)))
                            withContext(Dispatchers.IO){port.context.skyTargets()} else emptyList()
                        if(!port.config.readOnly && researchApps.externalNoteTask(task)){
                            val prefs=port.context.getSharedPreferences("studio",0)
                            val policy=ToolReviewGate(prefs)
                            fun checkTask(){
                                port.checkDevice()
                                check(port.config.validFor(prefs) && policy.permitted(phoneTool,JSONObject().put("task",task)) &&
                                    listOf(SkyTool.Observe,SkyTool.Type,SkyTool.Tap,SkyTool.Back,SkyTool.Swipe,SkyTool.OpenApp)
                                        .all {policy.deviceAllowed(it.wire,JSONObject())}){"任务权限已改变"}
                            }
                            port.reset()
                            val response=try {
                                withTimeout(180000){
                                    DeviceResearch(port.context,port.overlay,port.screen,port.config,::checkTask).execute(task,port.parent,port.handoff?.reportUsage)
                                }
                            }catch(e:ResearchIssue){
                                "尚未完成 · "+e.explanation
                            }

                            return@async if(response.startsWith("尚未完成"))"本轮已停止 · $response" else "助手 · $response"
                        }
                        if(!port.config.readOnly && request.handoff?.firstApp.isNullOrBlank() && researchApps.internalResearchTask(task)){
                            val browser=withContext(Dispatchers.Main.immediate){
                                ResearchRun.start(port.context,port.config,request,inService=true)
                            }
                            val response=try {browser.result.await()}finally {browser.stop()}

                            return@async if(request.handoff!=null)ResearchFiles.handoff(response) else "助手 · "+response
                        }
                        if(saved==null){
                            val destination=port.prepare(request)
                            val opened=port.launchOnly(task)
                            if(opened!=null){

                                return@async "助手 · "+opened
                            }
                            if(port.config.quickTap && destination!=null){
                                val instruction=destination.tapInstruction(task)
                                if(instruction!=task)run=SkyProgress(instruction,SystemClock::elapsedRealtime)
                            }
                        }
                        drivePhoneRound(port,run)
                    }catch(e:SkyPause){
                        pause=e.reason
                        "尚未完成 · ${e.reason}\n${run.label}"
                    }catch(e:SkySwitch){
                        "前台已切换，旧任务已停止。请在目标应用发出新指令。"
                    }catch(e:TimeoutCancellationException){
                        currentCoroutineContext().ensureActive()
                        "本轮超时，请先核对画面。"
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        currentCoroutineContext().ensureActive()
                        port.checkDevice()
                        "本轮已停止 · "+skyFailure(e,"请检查模型服务或应用画面")
                    }
                }
                select<SkyEntry?> {
                    panel.requests.onReceive {it}
                    round.onAwait {answer->
                        speech?.cancelAndJoin()
                        if(pause!=null){
                            saved=run
                            request.handoff?.takeIf {it.result.isActive}?.progress?.value=answer
                            panel.pauseTask(answer+"\n请核对当前页面，4 分钟内可以继续。")
                        }else {
                            saved=null
                            if(port.api is AccessibilityInput)port.api.skyInterrupt()
                            complete(answer)
                            if(answer.startsWith("助手 · "))port.rememberTarget()
                            panel.idle(answer)
                            if(!run.leaveDraft && request.fromChat && port.config.binding!=null && answer.startsWith("助手 · ")){
                                port.checkDevice()
                                withContext(Dispatchers.Main.immediate){panel.returnToChat()}
                            }
                        }
                        null
                    }
                }?.also {
                    complete("已从悬浮窗打断")
                    if(it!=SkyEntry.Speech)speech?.cancel()
                    round.cancel()
                    port.api.skyInterrupt()
                    round.join()
                    if(it==SkyEntry.Speech){
                        val spoken=withTimeoutOrNull(8000){speech?.await()}.orEmpty()
                        withContext(Dispatchers.Main.immediate){panel.spoken(spoken)}
                    }
                    speech?.cancelAndJoin()
                } ?: awaitInput()
            }
            if(entry==null){
                if(nextChat===releaseIdleScreen)break
                accept(checkNotNull(nextChat))
                nextChat=null
                port.reset()
                continue
            }
            // Cancelling the editor must not discard a paused task or replay
            // its last action. Only a submitted replacement ends that card.
            var choice=entry
            var replacement=""
            while(true){
                if(saved!=null && choice==SkyEntry.Resume)break
                replacement=withTimeout(skyIdleMs){panel.input(checkNotNull(choice))}.orEmpty().trim()
                if(saved==null || replacement.isNotEmpty())break
                panel.pauseTask(request.handoff?.progress?.value.orEmpty()+"\n请核对页面后继续。")
                choice=awaitInput()
            }
            if(saved!=null){
                panel.clearPause()
                if(choice==SkyEntry.Resume){
                    saved?.resume()
                    continue
                }
                complete("尚未完成 · 已改为新的悬浮窗任务")
                saved=null
            }
            port.reset()
            accept(SkyRequest(replacement,fromChat=false))
        }
    } finally {
        timer.cancel()
        cancellation?.dispose()
        complete("手机操作已停止")
        inbox.commands.cancel()
    }
}

class SkyDeviceService:Service(){
    companion object {
        private val notices=kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity=1)
        internal val outcomes:kotlinx.coroutines.flow.SharedFlow<String> = notices
        @Volatile private var chatInbox:SkyChatInbox?=null
        internal fun inConversation(context:Context)=chatInbox?.config?.binding?.let {it==SkyBinding.current(context)}==true
        // A rendezvous succeeds only when the previous task is idle. Never
        // cancel ongoing input, a pending approval or a different conversation.
        internal suspend fun prepareScreen(context:Context,screen:PhoneScreen){
            val box=chatInbox ?: return
            if(box.config.binding!=SkyBinding.current(context) || box.config.virtual==(screen==PhoneScreen.Virtual))return
            check(box.commands.trySend(releaseIdleScreen).isSuccess){"前一个手机任务仍在运行，未切换屏幕"}
            check(withTimeoutOrNull(3000){while(running)delay(24);true}==true){"正在释放上一个操作屏幕"}
        }
        internal fun submitChat(context:Context,request:SkyRequest,endpoint:String,model:String,engine:ModelEngine):Boolean {
            val box=chatInbox ?: return false
            val cfg=box.config
            if(request.handoff?.screen?.let {cfg.virtual!=(it==PhoneScreen.Virtual)}==true)return false
            val prefs=context.getSharedPreferences("studio",0)
            if(cfg.binding!=SkyBinding.current(context) || !cfg.validFor(prefs) || cfg.chatModel!=model || cfg.endpoint!=endpoint ||
                cfg.engine!=engine || request.task.isBlank() || request.task.length>1200)return false
            val rules=ToolReviewPolicy.decode(prefs.getString(ToolReviewPolicy.key,"").orEmpty())
            if(request.handoff?.parent?.binding?.let {it!=cfg.binding}==true)return false
            if(request.handoff==null && !rules.allowsDirectPhone())return false
            return box.commands.trySend(request).isSuccess
        }
        private const val SHOW="com.alky.aide.sky.SHOW"
        internal fun reveal(context:Context):Boolean {
            if(!running || !inConversation(context) || chatInbox?.config?.virtual==true)return false
            context.startService(Intent(context,SkyDeviceService::class.java).setAction(SHOW))
            return true
        }
        private const val STOP="com.alky.aide.sky.STOP"
        private const val CHANNEL="sky_device"
        private class Pending(val nonce:String,val config:SkyLaunch,val request:SkyRequest)
        private val next=AtomicReference<Pending?>()
        @Volatile private var running=false
        internal fun start(context:Context,config:SkyLaunch,data:Intent?,request:SkyRequest){
            check(config.controlsOnly==(data==null))
            check(request.handoff?.screen?.let {config.virtual==(it==PhoneScreen.Virtual)}!=false){"操作屏幕与授权不一致"}
            val slot=Pending(UUID.randomUUID().toString(),config,request)
            check(!running && next.compareAndSet(null,slot)){"已有手机操作在运行"}
            try {
                context.startForegroundService(Intent(context,SkyDeviceService::class.java)
                    .putExtra("nonce",slot.nonce).putExtra("capture",data))
            }catch(e:Exception){next.compareAndSet(slot,null);throw e}
        }
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var overlay:SkyOverlay?=null
    private var capture:SkyCapture?=null
    private var session:Job?=null
    @Volatile private var api:SkyInput?=null
    private var handoff:PhoneHandoff?=null
    private var ended=false
    private val prefs by lazy {getSharedPreferences("studio",MODE_PRIVATE)}
    private var changes:android.content.SharedPreferences.OnSharedPreferenceChangeListener?=null
    private fun finish(){
        if(ended)return
        ended=true
        changes?.let {prefs.unregisterOnSharedPreferenceChangeListener(it)}
        changes=null
        val active=chatInbox!=null
        chatInbox=null
        handoff?.result?.complete("手机操作已停止")
        if(session?.isActive==true && active)notices.tryEmit("手机操作已停止")
        session?.cancel()
        api?.let {remote->Thread({runCatching {remote.skyCancel()}},"sky-stop").start()}
        release()
        overlay?.close()
        stopSelf()
    }
    private fun release(){
        val prev=capture
        capture=null
        runCatching {prev?.close()}
        stopForeground(STOP_FOREGROUND_REMOVE)
    }
    override fun onDestroy(){
        finish()
        scope.cancel()
        running=false
        super.onDestroy()
    }
    override fun onBind(intent:Intent?)=null
    @Suppress("DEPRECATION")
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action==STOP){finish();return START_NOT_STICKY}
        if(intent?.action==SHOW){
            if(running && inConversation(this))overlay?.reveal() else if(!running)stopSelf()
            return START_NOT_STICKY
        }
        if(running)return START_NOT_STICKY
        val slot=next.getAndSet(null)
        val data=intent?.getParcelableExtra<Intent>("capture")
        if(slot==null || slot.config.controlsOnly!=(data==null) || slot.nonce!=intent?.getStringExtra("nonce")){
            stopSelf()
            return START_NOT_STICKY
        }
        running=true
        val config=slot.config
        handoff=slot.request.handoff
        slot.request.handoff?.result?.invokeOnCompletion {cause->
            if(cause is CancellationException)scope.launch {finish()}
        }
        val stop=PendingIntent.getService(this,1,Intent(this,SkyDeviceService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL,uiString(R.string.chat_phone),NotificationManager.IMPORTANCE_LOW))
        val view=PendingIntent.getActivity(this,4271,Intent(this,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun notice(text:String)=Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(if(config.virtual)uiString(R.string.chat_notice_virtual) else uiString(R.string.chat_notice_phone)).setContentText(chatLabel(text))
            .setOnlyAlertOnce(true).setContentIntent(view).setOngoing(true)
            .addAction(Notification.Action.Builder(null,uiString(R.string.chat_stop),stop).build()).build()
        fun foreground(direct:Boolean){
            val notification=notice(if(config.virtual)uiString(R.string.chat_notice_connect) else
                (if(config.readOnly)uiString(R.string.chat_notice_readonly) else uiString(R.string.chat_current))+" · "+uiString(if(direct)R.string.chat_notice_controls else R.string.chat_notice_sharing))
            val microphone=if(config.voice && Build.VERSION.SDK_INT>=30)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            val source=when {
                !direct->ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                Build.VERSION.SDK_INT>=34->ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                else->0
            }
            startForeground(4271,notification,source or microphone)
        }
        try {
            foreground(config.controlsOnly)
            val wm=getSystemService(WindowManager::class.java)
            val size=if(config.virtual)Point(720,1280) else if(Build.VERSION.SDK_INT>=30)wm.maximumWindowMetrics.bounds.let {Point(it.width(),it.height())}
                else Point().also {wm.defaultDisplay.getRealSize(it)}
            check(size.x in 240..8192 && size.y in size.x..8192){"请使用竖屏"}
            val panel=if(config.virtual)null else SkyOverlay(this,config.voice,size.x,size.y,::finish)
            overlay=panel
            panel?.show(open=slot.request.task.isBlank())
            config.binding?.let {panel?.follow(it)}
            val frames=data?.let {grant->
                val projection=checkNotNull(getSystemService(MediaProjectionManager::class.java)
                    .getMediaProjection(Activity.RESULT_OK,grant))
                SkyCapture(projection,size.x,size.y,this,::finish).also {capture=it;it.start()}
            }
            check(slot.request.handoff?.result?.isActive!=false){"任务已取消"}
            val review=ToolReviewGate(prefs)
            changes=android.content.SharedPreferences.OnSharedPreferenceChangeListener {_,key->
                if(key==null || key.startsWith("phone.") || key in setOf("toolGroups","agentDeniedTools","url","model","modelEngine","chatModel")){
                    if(!config.validFor(prefs))finish()
                }else if(key==ToolReviewPolicy.key && !review.deviceAllowed(SkyTool.Observe.wire,JSONObject()))finish()
            }.also {prefs.registerOnSharedPreferenceChangeListener(it)}
            check(config.validFor(prefs)){"手机操作设置已改变"}
            check(review.deviceAllowed(SkyTool.Observe.wire,JSONObject())){"安全规则禁止读取手机画面"}
            check(config.binding==null || config.binding==SkyBinding.current(this)){"当前对话已切换"}
            session=scope.launch {
                val summary=try {
                    suspend fun drive(remote:SkyInput,display:PhoneDisplay?=null){
                        api=remote
                        try {
                            val port=DevicePort(this@SkyDeviceService,config,remote,size,frames,panel,display){
                                withContext(Dispatchers.Main.immediate){
                                    check(!ended && capture!=null)
                                    capture?.close()
                                    capture=null
                                    foreground(true)
                                }
                            }
                            val inbox=SkyChatInbox(config)
                            chatInbox=inbox
                            try {
                                if(display==null)deviceSession(port,inbox,slot.request)
                                else virtualDeviceSession(port,inbox,slot.request,{scope.launch {finish()}}){text->
                                    scope.launch {
                                        if(!ended)runCatching {getSystemService(NotificationManager::class.java).notify(4271,notice(text))}
                                    }
                                }
                            }
                            finally {if(chatInbox===inbox)chatInbox=null}
                        } finally {api=null;runCatching {remote.skyCancel()}}
                    }
                    if(config.virtual){
                        val service=checkNotNull(SkyAccessibility.connected){"请开启无障碍"}
                        val channel=checkNotNull(virtualChannel(config.channel)){"请检查虚拟屏幕的授权通道"}
                        check(config.controlsOnly && frames==null && config.accessibility && !config.voice && !config.readOnly)
                        withVirtualScreen(applicationContext,channel){screen->
                            val display=PhoneDisplay(applicationContext,config,screen,service)
                            display.checkAccess()
                            drive(AccessibilityInput(service,size,display),display)
                        }
                    }else if(config.accessibility)withContext(Dispatchers.IO){
                        drive(AccessibilityInput(checkNotNull(SkyAccessibility.connected){"请重新启用无障碍"},size))
                    }else if(config.channel=="Root" && !DeviceAccess.rootBroker())withContext(Dispatchers.IO){
                        check(runCatching {ProjectCommands.rootUid()=="0"}.getOrDefault(false)){"请在 Root 管理器中授权 AIDE 或选择无障碍"}
                        drive(RootInput())
                    }else DeviceAccess.broker(this@SkyDeviceService,rootRequired=config.channel=="Root"){drive(BrokerInput(it))}
                    "会话结束"
                }catch(e:TimeoutCancellationException){"等待超时，手机操作已结束"}
                catch(e:CancellationException){
                    // A later chat handoff can be cancelled independently of the
                    // initial request. Tear down the projection and idle overlay too.
                    finish()
                    throw e
                }
                catch(e:Exception){
                    if(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
                        Log.w("SkyQA","session failed: "+e.javaClass.simpleName+" at "+e.stackTrace.firstOrNull {it.className.startsWith(packageName)})
                    "已停止 · "+skyFailure(e,"请检查模型服务、前台窗口和设备授权")
                } finally {release()}
                if(!ended){
                    handoff?.result?.complete(summary)
                    notices.tryEmit("手机操作 · "+summary.take(180))
                    if(panel!=null && summary!="会话结束"){
                        panel.result(summary)
                        delay(12000)
                    }
                    finish()
                }
            }
        }catch(e:Exception){
            android.widget.Toast.makeText(this,e.message ?: uiString(R.string.chat_notice_error),android.widget.Toast.LENGTH_SHORT).show()
            finish()
        }
        return START_NOT_STICKY
    }
}
