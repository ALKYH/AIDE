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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

private class SkyChanged:IllegalStateException("画面持续变化，请在稳定后重试")
private class SkySwitch:IllegalStateException("前台窗口已切换")

private class DevicePort(
    val context:Context, val config:SkyLaunch, val api:IProjectDevice,
    val screen:Point, val capture:SkyCapture, val overlay:SkyOverlay
):SkydivePort {
    private val trace=context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0
    fun timing(stage:String,start:Long){
        if(trace)Log.d("SkyTiming","$stage ms="+(SystemClock.elapsedRealtime()-start))
    }
    private val review=ToolReviewGate(context.getSharedPreferences("studio",Context.MODE_PRIVATE))
    private fun checkPolicy(tool:SkyTool){
        check(review.deviceAllowed(tool.wire,JSONObject())){"当前安全规则不允许此手机操作"}
    }
    private var expected:SkyTarget?=config.initial
    private var app:SkyTarget?=null
    val completed=mutableListOf<String>()
    var requests=0
    private var window=""
    override val target get()=checkNotNull(app).pkg
    val follow get()=config.target==null
    // /device has a visible, session-scoped mode. Project sandbox preferences do not apply.
    override fun authorized(tool:SkyTool)=(tool!=SkyTool.OpenApp || follow) && (!config.readOnly || tool==SkyTool.Observe) &&
        Settings.canDrawOverlays(context) && runCatching {DeviceAccess.brokerReady()}.getOrDefault(false)
    fun reset(){app=null;window="";expected=null}
    suspend fun startFromOverlay(task:String){
        if(!follow || config.readOnly || config.endpoint.isBlank() || task.isBlank() || (config.quickTap && SkyQuickTap.parse(task)!=null))return
        val destination=context.skyTargets().firstRequestedApp(task) ?: return
        openApp(destination)
    }
    private suspend fun openApp(destination:SkyTarget){
        currentCoroutineContext().ensureActive()
        checkPolicy(SkyTool.OpenApp)
        api.skyInterrupt()
        overlay.state("打开 "+destination.label)
        withContext(Dispatchers.Main.immediate){
            checkDevice()
            context.launchSkyApp(destination)
        }
        expected=destination
        delay(350)
    }
    fun checkDevice(){
        check(context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            authorized(SkyTool.Observe)){"设备锁定或授权已改变"}
    }

    fun guard(){
        checkDevice()
        val bound=checkNotNull(app)
        if(runCatching {api.skyWindow(bound.pkg,bound.uid)}.getOrNull()!=window)throw SkySwitch()
    }

    // Only watch while a model request is in flight. A device action can itself open
    // another Activity. Rebind before observing its result, never reuse the previous input ticket.
    suspend fun <T> guarded(block:suspend ()->T):T=coroutineScope {
        guard()
        val watcher=launch {
            var nextGuard=SystemClock.elapsedRealtime()+900
            while(isActive){
                delay(90)
                if(capture.changed)throw SkyChanged()
                if(SystemClock.elapsedRealtime()>=nextGuard){
                    guard()
                    nextGuard=SystemClock.elapsedRealtime()+900
                }
            }
        }
        try {block().also {guard();if(capture.changed)throw SkyChanged()}} finally {watcher.cancelAndJoin()}
    }

    private suspend fun bind(){
        if(!follow && app!=null){guard();return}
        val fixed=expected ?: config.target
        var waiting=false
        while(true){
            currentCoroutineContext().ensureActive()
            checkDevice()
            val pkg=try {api.skyForeground()}catch(_:IllegalStateException){null}
            val next=if(pkg==null || (fixed!=null && pkg!=fixed.pkg))null
                else context.skyTarget(pkg)?.takeIf {fixed==null || it.uid==fixed.uid}
            val key=next?.let {try {api.skyWindow(it.pkg,it.uid)}catch(_:IllegalStateException){null}}
            if(next==null || key==null){
                if(!waiting)overlay.state(if(follow)"请切换到要操作的应用" else "等待目标应用")
                waiting=true
                if(follow)app=null
                delay(300)
                continue
            }
            expected=null
            app=next
            window=key
            overlay.app(next.label)
            return
        }
    }

    override suspend fun observe():SkyFrame {
        overlay.state("检查前台")
        // Do not leave a previous action waiting to capture an unrelated app indefinitely.
        if(expected!=null)withTimeout(9000){bind()} else if(app==null)bind() else withTimeout(4500){bind()}
        currentCoroutineContext().ensureActive()
        val selected=checkNotNull(app)
        checkPolicy(SkyTool.Observe)
        val start=SystemClock.elapsedRealtime()
        val frame=JSONObject(api.skyObserve(selected.pkg,selected.uid,window))
        check(frame.getInt("w")==screen.x && frame.getInt("h")==screen.y){"当前窗口与主屏尺寸不一致，请退出分屏或小窗"}
        timing(if(frame.optBoolean("live"))"tree-live" else "tree-dump",start)
        val captureStart=SystemClock.elapsedRealtime()
        val image=capture.jpeg(overlay,frame.getInt("appTop"),frame.getInt("keyboardTop"))
        guard()
        timing("capture-and-guard",captureStart)
        val controls="Foreground package: "+selected.pkg+"\n"+frame.getString("controls")
        return SkyFrame(frame.getString("frame"),image,controls)
    }
    override suspend fun apply(action:SkyAction) {
        if(action.op==SkyTool.OpenApp){
            check(follow && !config.readOnly)
            val destination=context.skyTargets().resolveApp(action.text) ?: error("未找到唯一的可用应用，请使用准确名称或包名")
            guard()
            openApp(destination)
            return
        }
        if(capture.changed)throw SkyChanged()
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
        try {
            api.skyAct(action.frame,op,points["x"] ?: 0,points["y"] ?: 0,
                points["endX"] ?: 0,points["endY"] ?: 0,action.text)
        }catch(e:IllegalStateException){
            // Only the pre-dispatch digest mismatch guarantees that no input was sent.
            if(e.message==skyStaleFrame)throw SkyChanged()
            throw e
        }
        timing("act-and-settle",start)
        // The bridge waits for a target UI event or its bounded settling interval.
        currentCoroutineContext().ensureActive()
    }
}

private suspend fun deviceConversation(port:DevicePort,task:String):String {
    val config=port.config
    val turn=SkydiveTurn(port,SystemClock::elapsedRealtime)
    val watch=turn.tools.size==1
    val policy=if(watch)"Describe the supplied screen. No actions are permitted." else
        "Available actions: "+turn.tools.sorted().joinToString()+". Use only one function call per response."
    val boundary=if(port.follow && !watch)"Open or switch apps when needed with skydive_open_app(frame,text). Use an exact app label or package. Verify the current foreground each time."
        else "Stay in this foreground window."
    val progress=if(port.completed.isEmpty())"" else
        "The window changed. Already dispatched actions: "+port.completed.joinToString()+". Verify before continuing. Do not repeat them."
    val instructions="$progress Use the supplied Android screenshot and frame ID directly. $skyFrameInstructions"
    val history=JSONArray().put(msg("system","$instructions $policy $boundary"+
        " Only type ordinary ASCII. Never interact with account, payment, security or system settings."+
        " Do not send messages, post, delete data, submit forms or change permissions."+
        " Prefer a direct tool call without narration. Only observe again if the supplied frame is stale or incomplete. Give a short final result in Chinese."))
    val quick=if(config.quickTap && !watch && port.completed.isEmpty())SkyQuickTap.parse(task) else null
    check(quick!=null || config.endpoint.isNotBlank()){"请配置模型服务，当前仅支持快捷点击"}
    fun connect()=config.clientFactory?.invoke() ?:
        skyClient(port.context,config.engine,config.endpoint,config.model,config.key,config.lowEffort,config.realtime)
    // Overlap the TLS upgrade with the first observation. No screen data goes out until guard().
    val early=if(config.realtime && quick==null)connect() else null
    try {
        val first=turn.execute("local-start",SkyTool.Observe.wire,JSONObject()){error("观察不应执行输入")}
        if(quick!=null){
            var current=first
            val original=port.target
            repeat(quick.count){index->
                check(port.target==original){"已切换应用，停止连续点击"}
                val args=checkNotNull(quick.resolve(current.frame)){"未找到唯一且可操作的同名按钮，已停止"}
                current=turn.execute("quick-$index",SkyTool.Tap.wire,args){prompt->
                    port.overlay.present(prompt)
                    true
                }
                port.completed.add("tap in $original")
                if(index+1<quick.count)check(current.changed==true){"画面未变化，已停止连续点击"}
            }
            return "已向「${quick.label}」发送 ${quick.count} 次点击 · "+current.summary.substringAfter(" · ")
        }
        history.put(skyInitialRequest(task,first.frame))
        val client=early ?: connect()
        try {
            repeat(20){step->
                check(++port.requests<=20){"本轮已达到 20 次请求上限"}
                turn.checkLive()
                port.overlay.state("分析第 "+(step+1)+" 帧")
                val requestStart=SystemClock.elapsedRealtime()
                val answer=port.guarded {
                    coroutineScope {
                        val text=Channel<String>(Channel.CONFLATED)
                        val writer=launch(Dispatchers.Main.immediate){for(value in text)port.overlay.reply(value)}
                        try {client.next(history,turn.tools){text.trySend(it)}}
                        finally {text.close();writer.cancelAndJoin()}
                    }
                }
                port.timing("model-and-guards",requestStart)
                expireSkyFrame(history,task)
                val call=skyCall(answer,turn.tools)
                val reply=(answer.opt("content") as? String).orEmpty().trim()
                if(call==null){
                    return reply.ifBlank {"模型已结束"}
                }
                check(port.requests<20){"已达到 20 次请求上限"}
                withContext(Dispatchers.Main.immediate){port.overlay.reply(reply)}
                history.put(answer)
                val receipt=turn.execute(call.id,call.name,call.args){prompt->
                    port.overlay.present(prompt)
                    true
                }
                if(call.name!=SkyTool.Observe.wire)port.completed.add(call.name+" in "+port.target)
                history.put(receipt.toolResult(call.id))
            }
        }
        finally {if(early==null)client.close()}
    } finally {
        port.capture.pause()
        early?.close()
        turn.stop()
        runCatching {port.api.skyInterrupt()}
    }
    error("操作结束")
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
private suspend fun deviceSession(port:DevicePort,publish:(String)->Unit):Unit=coroutineScope {
    val panel=port.overlay
    var task=port.config.task
    var fromOverlay=false
    val timer=launch {while(isActive){delay(1200);port.checkDevice()}}
    try {
        while(isActive){
            port.checkDevice()
            val entry=if(task.isBlank()){
                panel.idle()
                panel.requests.receive()
            }else{
                panel.task(task)
                port.completed.clear()
                port.requests=0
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
                        if(fromOverlay)port.startFromOverlay(task)
                        var switches=0
                        var refreshes=0
                        var answer:String
                        while(true){
                            try {answer=deviceConversation(port,task);break}
                            catch(e:SkyChanged){
                                if(!port.config.realtime || ++refreshes>3 || (port.config.quickTap && SkyQuickTap.parse(task)!=null))throw e
                                port.guard()
                                panel.state("画面有变化，重新观察")
                                delay(160L*refreshes)
                            }
                            catch(e:SkySwitch){
                                if(port.config.quickTap && SkyQuickTap.parse(task)!=null)throw e
                                if(!port.follow || ++switches>3)throw e
                                port.checkDevice()
                                port.api.skyInterrupt()
                                port.reset()
                                panel.state("已切换应用，重新观察")
                                delay(450)
                            }
                        }
                        publish(answer)
                        "助手 · "+answer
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
                        port.config.handoff?.result?.complete(answer)
                        panel.idle(answer)
                        null
                    }
                }?.also {
                    port.config.handoff?.result?.complete("已切换到悬浮窗新任务")
                    if(it!=SkyEntry.Speech)speech?.cancel()
                    round.cancel()
                    port.api.skyInterrupt()
                    round.join()
                    if(it==SkyEntry.Speech){
                        val spoken=withTimeoutOrNull(8000){speech?.await()}.orEmpty()
                        withContext(Dispatchers.Main.immediate){panel.spoken(spoken)}
                    }
                    speech?.cancelAndJoin()
                } ?: panel.requests.receive()
            }
            port.reset()
            task=panel.input(entry).orEmpty()
            fromOverlay=true
        }
    } finally {timer.cancel()}
}

class SkyDeviceService:Service(){
    companion object {
        private val notices=kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity=1)
        internal val outcomes:kotlinx.coroutines.flow.SharedFlow<String> = notices
        private const val STOP="com.alky.aide.sky.STOP"
        private const val CHANNEL="sky_device"
        private val next=AtomicReference<Pair<String,SkyLaunch>?>()
        @Volatile private var running=false
        internal fun start(context:Context,config:SkyLaunch,data:Intent){
            val slot=UUID.randomUUID().toString() to config
            check(!running && next.compareAndSet(null,slot)){"已有手机操作在运行"}
            try {
                context.startForegroundService(Intent(context,SkyDeviceService::class.java)
                    .putExtra("nonce",slot.first).putExtra("capture",data))
            }catch(e:Exception){next.compareAndSet(slot,null);throw e}
        }
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var overlay:SkyOverlay?=null
    private var capture:SkyCapture?=null
    private var session:Job?=null
    @Volatile private var api:IProjectDevice?=null
    private var handoff:PhoneHandoff?=null
    private var ended=false
    private fun finish(){
        if(ended)return
        ended=true
        handoff?.result?.complete("手机操作已停止")
        if(session?.isActive==true && capture!=null)notices.tryEmit("手机操作已停止")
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
        if(running)return START_NOT_STICKY
        val slot=next.getAndSet(null)
        val data=intent?.getParcelableExtra<Intent>("capture")
        if(slot==null || data==null || slot.first!=intent.getStringExtra("nonce")){
            stopSelf()
            return START_NOT_STICKY
        }
        running=true
        val config=slot.second
        handoff=config.handoff
        config.handoff?.result?.invokeOnCompletion {cause->
            if(cause is CancellationException)scope.launch {finish()}
        }
        val target=config.target
        val stop=PendingIntent.getService(this,1,Intent(this,SkyDeviceService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL,"手机操作",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("AIDE · 手机操作").setContentText(target?.pkg ?: "跟随前台应用").setOngoing(true)
            .addAction(Notification.Action.Builder(null,"停止",stop).build()).build()
        try {
            val microphone=if(config.voice && Build.VERSION.SDK_INT>=30)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            startForeground(4271,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or microphone)
            val wm=getSystemService(WindowManager::class.java)
            val size=if(Build.VERSION.SDK_INT>=30)wm.maximumWindowMetrics.bounds.let {Point(it.width(),it.height())}
                else Point().also {wm.defaultDisplay.getRealSize(it)}
            check(size.x in 240..8192 && size.y in size.x..8192){"请使用竖屏"}
            val panel=SkyOverlay(this,config.voice,size.x,size.y,::finish)
            overlay=panel
            panel.show()
            val projection=checkNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK,data))
            val frames=SkyCapture(projection,size.x,size.y,this,::finish)
            capture=frames
            frames.start()
            check(config.handoff?.result?.isActive!=false){"任务已取消"}
            val review=ToolReviewGate(getSharedPreferences("studio",MODE_PRIVATE))
            check(review.deviceAllowed(SkyTool.Observe.wire,JSONObject())){"安全规则禁止读取手机画面"}
            config.initial?.let {
                check(review.deviceAllowed(SkyTool.OpenApp.wire,JSONObject())){"安全规则禁止打开应用"}
                launchSkyApp(it)
            }
            session=scope.launch {
                val summary=try {
                    withTimeout(240000) {
                        DeviceAccess.broker(this@SkyDeviceService,config.root){remote->
                            api=remote
                            try {
                                val port=DevicePort(this@SkyDeviceService,config,remote,size,frames,panel)
                                deviceSession(port){notices.tryEmit("手机操作 · "+it.take(180))}
                            } finally {api=null;runCatching {remote.skyCancel()}}
                        }
                    }
                    "会话结束"
                }catch(e:TimeoutCancellationException){"会话已到期"}
                catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
                        Log.w("SkyQA","session failed: "+e.javaClass.simpleName+" at "+e.stackTrace.firstOrNull {it.className.startsWith(packageName)})
                    "已停止 · "+skyFailure(e,"请检查模型服务、前台窗口和设备授权")
                } finally {release()}
                if(!ended){
                    handoff?.result?.complete(summary)
                    notices.tryEmit("手机操作 · "+summary.take(180))
                    panel.result(summary)
                    delay(12000)
                    finish()
                }
            }
        }catch(e:Exception){
            android.widget.Toast.makeText(this,e.message ?: "启动失败",android.widget.Toast.LENGTH_SHORT).show()
            finish()
        }
        return START_NOT_STICKY
    }
}
