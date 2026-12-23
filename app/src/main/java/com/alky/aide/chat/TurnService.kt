package com.alky.aide

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.Job

/** One user-initiated model exchange. Never persist credentials or replay tools on restart. */
internal object TaskAlerts {
    const val route="com.alky.aide.TASK"
    const val running=7110
    private const val attention=7111
    private const val result=7112
    private const val build=7113
    @Volatile private var visible=false
    private var waiting:String?=null

    private fun Context.manager()=getSystemService(NotificationManager::class.java)
    private fun Context.notice(title:String,body:String,channel:String,page:Int):Notification.Builder {
        val quiet=channel=="turns"
        manager().createNotificationChannel(NotificationChannel(channel,if(quiet)"正在执行" else "任务与确认",
            if(quiet)NotificationManager.IMPORTANCE_LOW else NotificationManager.IMPORTANCE_DEFAULT))
        val target=Intent(this,Studio::class.java).setAction(route).putExtra("page",page)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return Notification.Builder(this,channel).setSmallIcon(R.drawable.ic_turn)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentTitle(title).setContentText(body)
            .setContentIntent(PendingIntent.getActivity(this,page,target,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    fun ongoing(ctx:Context,token:String):Notification {
        val cancel=Intent(ctx,TurnService::class.java).setAction("stop").setData(android.net.Uri.parse("aide:$token"))
        return ctx.notice("助手正在执行","点按返回对话","turns",0).setOngoing(true).setOnlyAlertOnce(true)
            .apply {if(Build.VERSION.SDK_INT>=31)setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)}
            .addAction(Notification.Action.Builder(null,"停止",PendingIntent.getService(ctx,0,cancel,PendingIntent.FLAG_IMMUTABLE)).build()).build()
    }

    fun visibility(ctx:Context,shown:Boolean){
        visible=shown
        if(shown)listOf(attention,result,build).forEach {ctx.manager().cancel(it)}
        else waiting?.let {prompt(ctx,it)}
    }

    private fun post(ctx:Context,id:Int,title:String,body:String,page:Int=0){
        if(visible || !ctx.manager().areNotificationsEnabled())return
        if(ctx.getSharedPreferences("studio",0).getString("taskAlerts","开")!="开")return
        runCatching {ctx.manager().notify(id,ctx.notice(title,body,"task_results",page).setAutoCancel(true).build())}
    }

    fun prompt(ctx:Context,title:String?){
        waiting=title
        TurnService.waiting(title!=null)
        if(title==null)ctx.manager().cancel(attention)
        else post(ctx,attention,title,"返回 AIDE 后继续")
    }

    fun finished(ctx:Context,failed:Boolean){
        post(ctx,result,if(failed)"本轮执行失败" else "助手已完成本轮任务","点按查看对话")
    }

    fun built(ctx:Context,ok:Boolean,title:String="构建",chat:Boolean=false){
        post(ctx,build,title+if(ok)"完成" else "失败",if(chat)"返回对话查看结果" else "返回构建页查看结果",if(chat)0 else 2)
    }

    fun timeout(ctx:Context)=post(ctx,result,"后台运行时间已用完","请返回对话查看已保存的进度")
}

class TurnService:Service(){
    companion object {
        // All changes on the main thread. A delayed notification action can only stop its own turn.
        private var token:String?=null
        private var work:Job?=null
        private var instance:TurnService?=null
        internal fun begin(ctx:Context,id:String,job:Job):Boolean {
            // Studio registers a LAZY job, installs its completion callback,
            // then starts it. Such a job isn't active yet, but is still valid.
            if(job.isCancelled || job.isCompleted)return false
            return runCatching {
                ctx.startForegroundService(Intent(ctx,TurnService::class.java))
                token=id
                work=job
                true
            }.getOrDefault(false)
        }
        internal fun waiting(value:Boolean){
            instance?.holdCpu(!value)
        }
        internal fun end(id:String){
            if(token!=id)return
            token=null
            work=null
            instance?.finish()
        }
    }
    private var lock:PowerManager.WakeLock?=null
    override fun onBind(intent:Intent?)=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val id=token
        if(id==null){stopSelf(startId);return START_NOT_STICKY}
        if(intent?.action=="stop"){
            if(intent.data?.schemeSpecificPart==id)work?.cancel()
            return START_NOT_STICKY
        }
        instance=this
        try {
            startForeground(TaskAlerts.running,TaskAlerts.ongoing(this,id),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            holdCpu(true)
        }catch(e:RuntimeException){
            android.util.Log.w("TurnService","后台运行受限",e)
            finish()
        }
        return START_NOT_STICKY
    }
    private fun holdCpu(enabled:Boolean){
        lock?.let {if(it.isHeld)it.release()}
        lock=null
        if(enabled)lock=getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"AIDE:turn").apply {acquire(10*60_000L)}
    }
    override fun onTimeout(startId:Int,fgsType:Int){
        work?.cancel()
        TaskAlerts.timeout(this)
        finish()
    }
    private fun finish(){
        if(instance===this)instance=null
        lock?.let {if(it.isHeld)it.release()}
        lock=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy(){
        if(instance===this){instance=null;work?.cancel()}
        lock?.let {if(it.isHeld)it.release()}
        super.onDestroy()
    }
}
