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

private class SkySwitch:IllegalStateException("前台窗口已切换")

private class DevicePort(
    val context:Context, val config:SkyLaunch, val api:IProjectDevice,
    val screen:Point, val capture:SkyCapture, val overlay:SkyOverlay
):SkydivePort {
    private var app:SkyTarget?=null
    private var window=""
    override val target get()=checkNotNull(app).pkg
    val follow get()=config.target==null
    private val prefs=context.getSharedPreferences("studio",Context.MODE_PRIVATE)
    override fun authorized(tool:SkyTool):Boolean {
        val groups=prefs.getString("toolGroups",toolGroups.keys.joinToString(",")).orEmpty().split(",")
        val denied=prefs.getString("agentDeniedTools","").orEmpty().split(",")
        return tool.grant in config.grants && tool.grant !in denied &&
            groups.any {tool.grant in toolGroups[it].orEmpty()} && Settings.canDrawOverlays(context) &&
            runCatching {DeviceAccess.brokerReady()}.getOrDefault(false)
    }
    fun reset(){app=null;window=""}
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

    // Only watch while a request/confirmation is in flight. An approved action can itself open
    // another Activity. Rebind before observing its result, never reuse the previous input ticket.
    suspend fun <T> guarded(block:suspend ()->T):T=coroutineScope {
        guard()
        val watcher=launch {while(isActive){delay(900);guard()}}
        try {block().also {guard()}} finally {watcher.cancelAndJoin()}
    }

    suspend fun bind(){
        if(!follow && app!=null){guard();return}
        val fixed=config.target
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
                delay(650)
                continue
            }
            val ask=follow && app!=next
            app=next
            window=key
            overlay.app(next.label)
            if(ask){
                try {guarded {overlay.share(next)}}
                catch(_:SkySwitch){app=null;waiting=false;continue}
                catch(e:Exception){app=null;throw e}
            }
            return
        }
    }

    override suspend fun observe():SkyFrame {
        overlay.state("检查前台")
        delay(350)
        bind()
        guard()
        val selected=checkNotNull(app)
        val frame=JSONObject(api.skyObserve(selected.pkg,selected.uid,window))
        check(frame.getInt("w")==screen.x && frame.getInt("h")==screen.y){"当前窗口与主屏尺寸不一致，请退出分屏或小窗"}
        val image=capture.jpeg(overlay,frame.getInt("appTop"),frame.getInt("keyboardTop"))
        guard()
        val controls="Foreground package: "+selected.pkg+"\n"+frame.getString("controls")
        return SkyFrame(frame.getString("frame"),image,controls)
    }
    override suspend fun apply(action:SkyAction) {
        val points=action.coordinates
        val op=when(action.op){
            SkyTool.Tap->1
            SkyTool.Swipe->2
            SkyTool.Type->3
            SkyTool.Back->4
            else->error("无效动作")
        }
        overlay.state("复核并执行")
        guard()
        currentCoroutineContext().ensureActive()
        api.skyAct(action.frame,op,points["x"] ?: 0,points["y"] ?: 0,
            points["endX"] ?: 0,points["endY"] ?: 0,action.text)
    }
}

private suspend fun deviceConversation(port:DevicePort,task:String):String {
    val config=port.config
    val turn=SkydiveTurn(port,SystemClock::elapsedRealtime)
    val watch=turn.tools.size==1
    val policy=if(watch)"Observe once and describe the screen. No actions are permitted." else
        "Available actions: "+turn.tools.sorted().joinToString()+". Use only one function call per response."
    val boundary=if(port.follow)"The user may approve switching apps. Check the foreground package on every frame."
        else "Stay in this foreground window."
    val history=JSONArray().put(msg("system",skyInstructions.replace("debug app","app")+" "+policy+" "+boundary+
        " Only type ordinary ASCII. Never interact with account, payment, security or system settings."+
        " Give brief user-facing progress in Chinese. End with a clear result."))
        .put(msg("user",task))
    try {
        skyClient(port.context,config.engine,config.endpoint,config.model,config.key).use {client->
            repeat(13){step->
                turn.checkLive()
                port.overlay.state(if(step==0)"连接模型" else "分析第 "+step+" 帧",true)
                val answer=port.guarded {
                    coroutineScope {
                        val text=Channel<String>(Channel.CONFLATED)
                        val writer=launch(Dispatchers.Main.immediate){for(value in text)port.overlay.reply(value)}
                        try {client.next(history,turn.tools){text.trySend(it)}}
                        finally {text.close();writer.cancelAndJoin()}
                    }
                }
                val call=skyCall(answer,turn.tools)
                val reply=(answer.opt("content") as? String).orEmpty().trim()
                if(call==null){
                    check(step>0){"模型没有调用观察工具，请在启动面板测试 API"}
                    return reply.ifBlank {"模型已结束"}
                }
                check(step<12){"已达到 12 次工具调用上限"}
                withContext(Dispatchers.Main.immediate){port.overlay.reply(reply)}
                history.put(answer)
                val receipt=turn.execute(call.id,call.name,call.args){prompt->
                    port.guarded {port.overlay.approve(prompt)}
                }
                history.put(receipt.toolResult(call.id))
            }
        }
    } finally {turn.stop()}
    error("操作结束")
}

// A voice interruption is a new turn with a fresh observation. Cancelling the old turn also closes
// its streaming connection, deferred approval and tool history before the microphone can open.
private suspend fun deviceSession(port:DevicePort,publish:(String)->Unit):String=coroutineScope {
    val panel=port.overlay
    val config=port.config
    var task=config.task
    var last=""
    var resuming=false
    val timer=launch {while(isActive){delay(1200);port.checkDevice()}}
    try {
        if(!port.follow)withTimeout(15000){port.bind()}
        while(true){
            port.checkDevice()
            if(task.isNotBlank()){
                panel.task(task)
                val round=async {
                    try {
                        port.bind()
                        val instruction=if(resuming)"前台已变更。请先观察新画面，勿重复已经完成的动作。原任务是\n"+task else task
                        deviceConversation(port,instruction)
                    }catch(e:SkySwitch){
                        if(!port.follow)throw e
                        port.reset()
                        ""
                    }
                }
                val done=select<String?>{
                    panel.voiceRequests.onReceive {null}
                    round.onAwait {it}
                }
                if(done==null)round.cancelAndJoin()
                else if(done.isEmpty()){
                    if(panel.resumeAfterSwitch()){resuming=true;continue}
                } else {
                    last=done
                    if(!config.voice)return@coroutineScope done
                    publish(done)
                    withContext(Dispatchers.Main.immediate){panel.result("助手 · "+done,true)}
                    panel.voiceRequests.receive()
                }
            }else {
                withContext(Dispatchers.Main.immediate){
                    panel.result(last.ifBlank {"打开目标应用，点「语音」说出任务。"},true)
                }
                panel.voiceRequests.receive()
            }
            resuming=false
            task=panel.dictate().orEmpty()
            if(task.isEmpty())last="本次听写已取消。可以重新说出任务。"
        }
        @Suppress("UNREACHABLE_CODE") last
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
    private var ended=false
    private fun finish(){
        if(ended)return
        ended=true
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
        val target=config.target
        val stop=PendingIntent.getService(this,1,Intent(this,SkyDeviceService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL,"手机操作",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("AIDE · 手机操作").setContentText(target?.pkg ?: "跟随前台应用 · 切换后需确认").setOngoing(true)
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
            if(target!=null){
                val app=checkNotNull(packageManager.getLaunchIntentForPackage(target.pkg)){"找不到目标应用"}
                startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
                }catch(e:TimeoutCancellationException){"会话或确认超时"}
                catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
                        Log.w("SkyQA","session failed: "+e.javaClass.simpleName+" at "+e.stackTrace.firstOrNull {it.className.startsWith(packageName)})
                    "已停止 · "+skyFailure(e,"请检查模型服务、前台窗口和设备授权")
                } finally {release()}
                if(!ended){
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
