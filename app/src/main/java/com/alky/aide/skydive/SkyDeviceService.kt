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
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

private class DevicePort(
    val context:Context, val config:SkyLaunch, val api:IProjectDevice, val window:String,
    val screen:Point, val capture:SkyCapture, val overlay:SkyOverlay
):SkydivePort {
    private val app=config.target
    override val target=app.pkg
    private val prefs=context.getSharedPreferences("studio",Context.MODE_PRIVATE)
    override fun authorized(tool:SkyTool):Boolean {
        val groups=prefs.getString("toolGroups",toolGroups.keys.joinToString(",")).orEmpty().split(",")
        val denied=prefs.getString("agentDeniedTools","").orEmpty().split(",")
        return tool.grant in config.grants && tool.grant !in denied &&
            groups.any {tool.grant in toolGroups[it].orEmpty()} && Settings.canDrawOverlays(context) &&
            runCatching {DeviceAccess.brokerReady()}.getOrDefault(false)
    }
    fun guard(){
        check(context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            authorized(SkyTool.Observe) && api.skyWindow(app.pkg,app.uid)==window){"前台或授权已改变"}
    }
    override suspend fun observe():SkyFrame {
        overlay.state("检查前台")
        delay(300)
        guard()
        val frame=JSONObject(api.skyObserve(app.pkg,app.uid,window))
        check(frame.getInt("w")==screen.x && frame.getInt("h")==screen.y){"仅支持主屏全屏操作"}
        val image=capture.jpeg(overlay,frame.getInt("keyboardTop"))
        guard()
        return SkyFrame(frame.getString("frame"),image,frame.getString("controls"))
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

private suspend fun deviceConversation(port:DevicePort):String {
    val config=port.config
    val turn=SkydiveTurn(port,SystemClock::elapsedRealtime)
    val watch=turn.tools.size==1
    val policy=if(watch)"Observe once and describe the screen. No actions are permitted." else
        "Available actions: "+turn.tools.sorted().joinToString()+". Use only one function call per response."
    val history=JSONArray().put(msg("system",skyInstructions.replace("debug app","app")+" "+policy+
        " Stay in this foreground window. Only type ordinary ASCII. Never interact with account, payment, security or system settings."))
        .put(msg("user",config.task))
    try {
        skyClient(port.context,config.engine,config.endpoint,config.model,config.key).use {client->
            repeat(13){step->
                turn.checkLive()
                port.guard()
                port.overlay.state(if(step==0)"连接模型" else "分析第 "+step+" 帧",true)
                val answer=client.next(history,turn.tools)
                port.guard()
                val call=skyCall(answer,turn.tools)
                if(call==null){
                    check(step>0){"模型没有调用观察工具，请在启动面板测试 API"}
                    return answer.optString("content").ifBlank {"模型已结束"}
                }
                check(step<12){"已达到 12 次工具调用上限"}
                history.put(answer)
                val receipt=turn.execute(call.id,call.name,call.args,port.overlay::approve)
                history.put(receipt.toolResult(call.id))
            }
        }
    } finally {turn.stop()}
    error("操作结束")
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
            val launch=checkNotNull(context.packageManager.getLaunchIntentForPackage(config.target.pkg)){"找不到目标应用"}
            val slot=UUID.randomUUID().toString() to config
            check(!running && next.compareAndSet(null,slot)){"已有手机操作在运行"}
            try {
                context.startForegroundService(Intent(context,SkyDeviceService::class.java)
                    .putExtra("nonce",slot.first).putExtra("capture",data))
                context.startActivity(launch)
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
            .setContentTitle("AIDE · 手机操作").setContentText(target.pkg).setOngoing(true)
            .addAction(Notification.Action.Builder(null,"停止",stop).build()).build()
        try {
            startForeground(4271,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val size=Point()
            getSystemService(WindowManager::class.java).defaultDisplay.getRealSize(size)
            check(size.x in 240..8192 && size.y in size.x..8192){"请使用竖屏"}
            val panel=SkyOverlay(this,target,size.x,size.y,::finish)
            overlay=panel
            panel.show()
            val projection=checkNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK,data))
            val frames=SkyCapture(projection,size.x,size.y,this,::finish)
            capture=frames
            frames.start()
            session=scope.launch {
                val summary=try {
                    withTimeout(240000) {
                        DeviceAccess.broker(this@SkyDeviceService,config.root){remote->
                            api=remote
                            try {
                                check(target in skyTargets()){"目标安装状态已改变"}
                                val window=withTimeout(12000){
                                    var id:String?=null
                                    while(id==null){
                                        delay(350)
                                        id=runCatching {remote.skyWindow(target.pkg,target.uid)}.getOrNull()
                                    }
                                    id
                                }
                                val port=DevicePort(this@SkyDeviceService,config,remote,window,size,frames,panel)
                                coroutineScope {
                                    val guard=launch {
                                        while(isActive){delay(950);port.guard()}
                                    }
                                    try {deviceConversation(port)} finally {guard.cancel()}
                                }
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
