package com.alky.aide

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import java.util.UUID

/** Display metadata only. Never retain a Studio activity, model output, paths or tool arguments. */
internal class TaskStatus(
    val app:Context, val token:String, val job:Job, val target:Pair<String,String>?,
    val title:String, val timed:Boolean=false
){
    val started=System.currentTimeMillis()
    var phase="正在准备"
    var prompt:String?=null
    var dismissed=false
    var receiver:BroadcastReceiver?=null
    var refresh:Runnable?=null
    val body get()=prompt ?: chatLabel(phase)
    val stopAction get()=app.packageName+".STOP_SCHEDULED."+token
}

internal object TaskAlerts {
    const val route="com.alky.aide.TASK"
    const val running=7110
    const val progressChannel="turns"
    const val resultChannel="task_results"
    private const val attention=7111
    private const val result=7112
    private const val build=7113
    private const val flow=7114
    private const val scheduled=7115
    private const val scheduledAttention=7116
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var visible=false
    private var waiting:String?=null
    private var timer:TaskStatus?=null

    private fun Context.manager()=getSystemService(NotificationManager::class.java)
    private fun Context.enabled()=getSharedPreferences("studio",0).getString("taskAlerts","开")=="开" &&
        manager().areNotificationsEnabled()

    fun ensureChannels(ctx:Context){
        ctx.manager().createNotificationChannels(listOf(
            NotificationChannel(progressChannel,uiString(R.string.chat_task_executing),NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(resultChannel,uiString(R.string.chat_task_updates),NotificationManager.IMPORTANCE_DEFAULT)
        ))
    }

    // Unique data prevents FLAG_UPDATE_CURRENT on one conversation from redirecting another.
    fun destination(ctx:Context,page:Int,target:Pair<String,String>?)=Intent(ctx,Studio::class.java)
        .setAction(route).putExtra("page",page)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        .apply {
            if(target!=null){
                putExtra("flowProject",target.first).putExtra("flowThread",target.second)
                data=Uri.Builder().scheme("aide-task").authority(ctx.packageName)
                    .appendPath(target.first).appendPath(target.second).build()
            }
        }

    private fun Context.notice(title:String,body:String,channel:String,page:Int,target:Pair<String,String>?=null):Notification.Builder {
        if(manager().getNotificationChannel(channel)==null)ensureChannels(this)
        return Notification.Builder(this,channel).setSmallIcon(R.drawable.ic_turn)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentTitle(title).setContentText(body)
            .setContentIntent(PendingIntent.getActivity(this,page,destination(this,page,target),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    fun ongoing(task:TaskStatus):Notification {
        val ctx=task.app
        val stop=if(task.timed) {
            PendingIntent.getBroadcast(ctx,0,Intent(task.stopAction).setPackage(ctx.packageName),PendingIntent.FLAG_IMMUTABLE)
        }else{
            val cancel=Intent(ctx,TurnService::class.java).setAction("stop").setData(Uri.fromParts("aide",task.token,null))
            PendingIntent.getService(ctx,0,cancel,PendingIntent.FLAG_IMMUTABLE)
        }
        return ctx.notice(task.title,task.body,progressChannel,0,task.target)
            .setCategory(Notification.CATEGORY_PROGRESS).setOnlyAlertOnce(true).setOngoing(true)
            .setWhen(task.started).setUsesChronometer(true)
            .apply {
                if(task.prompt==null)setProgress(0,0,true)
                if(task.timed)setTimeoutAfter(15*60_000L)
                else if(Build.VERSION.SDK_INT>=31)setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            .addAction(Notification.Action.Builder(null,uiString(R.string.chat_stop),stop).build()).build()
    }

    fun foregroundAllowed()=visible

    fun visibility(ctx:Context,shown:Boolean){
        if(!shown && ctx is Activity && ctx.isChangingConfigurations)return
        visible=shown
        if(shown)listOf(attention,result,build,flow,scheduled,scheduledAttention).forEach {ctx.manager().cancel(it)}
        else {
            waiting?.let {post(ctx,attention,it,uiString(R.string.chat_task_return),target=TurnService.current?.target)}
            timer?.let {refresh(it)}
        }
        overlay()
    }

    private fun post(ctx:Context,id:Int,title:String,body:String,page:Int=0,target:Pair<String,String>?=null){
        if(visible || !ctx.enabled())return
        runCatching {
            ctx.manager().notify(id,ctx.notice(title,body,resultChannel,page,target)
                .setOnlyAlertOnce(true).setAutoCancel(true).build())
        }
    }

    fun prompt(ctx:Context,title:String?){
        val turn=TurnService.current
        val scheduledTurn=timer
        if(turn==null && scheduledTurn!=null && FlowRuns.live?.timed==true){
            scheduledTurn.prompt=title?.let(::chatLabel)
            if(title==null)ctx.manager().cancel(scheduledAttention)
            refresh(scheduledTurn)
            return
        }
        waiting=title?.let(::chatLabel)
        if(turn!=null){
            turn.prompt=title?.let(::chatLabel)
            TurnService.waiting(title!=null)
            refresh(turn)
        }
        if(title==null)ctx.manager().cancel(attention)
        else post(ctx,attention,chatLabel(title),uiString(R.string.chat_task_return),target=turn?.target)
    }

    // A JobService already owns execution. Its stop action is a process-local broadcast
    // and can never start a service, replay work, or cancel the next scheduled slot.
    fun schedule(ctx:Context,project:String,id:String,job:Job,stage:String?,waiting:Boolean=false){
        val app=ctx.applicationContext
        if(Looper.myLooper()!=Looper.getMainLooper()){
            main.post {schedule(app,project,id,job,stage,waiting)}
            return
        }
        val current=timer
        if(stage==null || job.isCompleted || job.isCancelled){
            if(current!=null && current.job===job && current.target==(project to id)){
                timer=null
                current.receiver?.let {runCatching {app.unregisterReceiver(it)}}
                app.manager().cancel(scheduled)
                app.manager().cancel(scheduledAttention)
                clear(current)
            }
            return
        }
        val task=if(current==null){
            val created=TaskStatus(app,UUID.randomUUID().toString(),job,project to id,uiString(R.string.chat_task_timer),true)
            val receiver=object:BroadcastReceiver(){
                override fun onReceive(context:Context,intent:Intent){
                    if(timer===created && intent.action==created.stopAction)job.cancel()
                }
            }
            runCatching {
                ContextCompat.registerReceiver(app,receiver,IntentFilter(created.stopAction),ContextCompat.RECEIVER_NOT_EXPORTED)
                created.receiver=receiver
            }
            timer=created
            job.invokeOnCompletion {main.post {schedule(app,project,id,job,null)}}
            created
        }else{
            if(current.job!==job || current.target!=(project to id))return
            current
        }
        val changed=(task.prompt!=null)!=waiting
        task.phase=stage.take(96)
        task.prompt=if(waiting)task.phase else null
        if(changed && !waiting)app.manager().cancel(scheduledAttention)
        refresh(task,immediate=current==null || changed)
    }

    fun overlay(){
        TaskOverlay.render(if(visible)null else listOfNotNull(timer,TurnService.current)
            .filterNot {it.dismissed || it.job.isCancelled || it.job.isCompleted}
            .maxByOrNull {if(it.prompt!=null)2 else if(it.timed)0 else 1})
    }

    // Coalesce bursts of tool progress. Pending work must not repost a completed notification.
    fun refresh(task:TaskStatus,immediate:Boolean=true){
        if(!immediate){
            if(task.refresh==null){
                val update=Runnable {task.refresh=null;refresh(task)}
                task.refresh=update
                main.postDelayed(update,350)
            }
            return
        }
        task.refresh?.let {main.removeCallbacks(it)}
        task.refresh=null
        if(task.job.isCancelled || task.job.isCompleted)return
        val ctx=task.app
        if(task.timed){
            if(timer!==task)return
            if(!visible && ctx.enabled() && task.receiver!=null){
                runCatching {ctx.manager().notify(scheduled,ongoing(task))}
                if(task.prompt!=null)post(ctx,scheduledAttention,uiString(R.string.chat_task_timer_pending),task.body,target=task.target)
            }
        }else if(TurnService.current===task && TurnService.started()){
            runCatching {ctx.manager().notify(running,ongoing(task))}
        }
        overlay()
    }

    fun clear(task:TaskStatus){
        task.refresh?.let {main.removeCallbacks(it)}
        task.refresh=null
        if(!task.timed){
            waiting=null
            task.app.manager().cancel(attention)
        }
        overlay()
    }

    fun workflow(ctx:Context,project:String,id:String,failed:Boolean){
        post(ctx,flow,if(failed)uiString(R.string.chat_task_timer_stopped) else uiString(R.string.chat_task_timer_done),uiString(R.string.chat_task_open_flow),target=project to id)
    }

    fun finished(ctx:Context,failed:Boolean){
        post(ctx,result,if(failed)uiString(R.string.chat_turn_failed) else uiString(R.string.chat_task_done),uiString(R.string.chat_task_open_chat),target=TurnService.current?.target)
    }

    fun built(ctx:Context,ok:Boolean,title:String=uiString(R.string.chat_tool_build_group),chat:Boolean=false){
        post(ctx,build,uiString(if(ok)R.string.chat_operation_complete else R.string.chat_operation_failed, title),uiString(R.string.chat_task_open_results),0)
    }

    fun timeout(ctx:Context)=post(ctx,result,uiString(R.string.chat_task_timeout),uiString(R.string.chat_task_progress),target=TurnService.current?.target)
}

class TurnService:Service(){
    companion object {
        // Studio registers a LAZY job before starting it. All ownership changes run on Main.
        @Volatile internal var current:TaskStatus?=null
            private set
        private var instance:TurnService?=null
        internal fun started()=instance!=null
        internal fun canContinue(owner:String,project:String,thread:String):Boolean {
            val prior=current ?: return false
            return started() && prior.token==owner && prior.target==(project to thread) &&
                prior.job.isActive && prior.prompt==null
        }

        internal fun begin(ctx:Context,id:String,job:Job,project:String?=null,thread:String?=null,owner:String?=null):Boolean {
            if(job.isCancelled || job.isCompleted)return false
            if(owner!=null && project!=null && thread!=null && canContinue(owner,project,thread)){
                // One uninterrupted foreground service for an already submitted queue.
                // Rotate the stop token so a delayed tap cannot cancel the new message.
                val prior=checkNotNull(current)
                val next=TaskStatus(prior.app,id,job,prior.target,uiString(R.string.chat_task_queue))
                next.dismissed=prior.dismissed
                current=next
                TaskAlerts.clear(prior)
                TaskAlerts.refresh(next)
                return true
            }
            if(!TaskAlerts.foregroundAllowed())return false
            val previous=current
            if(previous!=null){
                if(!previous.job.isCompleted && !previous.job.isCancelled)return false
                end(previous.token)
            }
            val target=if(project!=null && thread!=null)project to thread else null
            val workflow=target!=null && FlowShelf(ctx,target.first).store.contains("item."+target.second)
            val task=TaskStatus(ctx.applicationContext,id,job,target,if(workflow)uiString(R.string.chat_task_flow) else uiString(R.string.chat_task_assistant))
            return runCatching {
                ctx.startForegroundService(Intent(ctx,TurnService::class.java))
                current=task
                true
            }.getOrDefault(false)
        }
        internal fun stage(text:String){
            val task=current ?: return
            if(Looper.myLooper()!=Looper.getMainLooper()){
                Handler(Looper.getMainLooper()).post {if(current===task)stage(text)}
                return
            }
            val next=text.take(96)
            if(next==task.phase || next.isBlank())return
            task.phase=next
            TaskAlerts.refresh(task,immediate=false)
        }
        internal fun waiting(value:Boolean){instance?.holdCpu(!value)}
        internal fun end(id:String){
            val task=current?.takeIf {it.token==id} ?: return
            current=null
            TaskAlerts.clear(task)
            instance?.finish()
        }
    }
    private val main=Handler(Looper.getMainLooper())
    private var lock:PowerManager.WakeLock?=null
    private val renew=Runnable {
        val task=current
        if(instance===this && task!=null && task.job.isActive && task.prompt==null)holdCpu(true)
        else holdCpu(false)
    }

    override fun onBind(intent:Intent?)=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val task=current
        if(task==null){stopSelf(startId);return START_NOT_STICKY}
        if(intent?.action=="stop"){
            if(intent.data?.schemeSpecificPart==task.token)task.job.cancel()
            return START_NOT_STICKY
        }
        try {
            startForeground(TaskAlerts.running,TaskAlerts.ongoing(task),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            instance=this
            holdCpu(task.prompt==null)
            TaskAlerts.overlay()
        }catch(e:RuntimeException){
            android.util.Log.w("TurnService","后台运行受限",e)
            finish()
        }
        return START_NOT_STICKY
    }
    private fun holdCpu(enabled:Boolean){
        main.removeCallbacks(renew)
        if(!enabled){
            lock?.let {if(it.isHeld)runCatching {it.release()}}
            lock=null
            return
        }
        // Keep a finite timeout even if Main hangs. Never hold while waiting for user input.
        runCatching {
            val cpu=lock ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"AIDE:turn").apply {setReferenceCounted(false)}
            cpu.acquire(10*60_000L)
            lock=cpu
            main.postDelayed(renew,8*60_000L)
        }
    }
    override fun onTimeout(startId:Int,fgsType:Int){
        if(instance!==this)return
        val task=current ?: return
        TaskAlerts.timeout(this)
        task.job.cancel()
        end(task.token)
    }
    private fun finish(){
        if(instance===this)instance=null
        holdCpu(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy(){
        if(instance===this){
            instance=null
            val task=current
            current=null
            if(task!=null){
                TaskAlerts.clear(task)
                task.job.cancel()
            }
        }
        holdCpu(false)
        super.onDestroy()
    }
}
