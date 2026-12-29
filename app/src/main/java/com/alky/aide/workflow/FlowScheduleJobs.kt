package com.alky.aide

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONObject

// A slot has a unique system job id. Replacing a rule never reuses a running
// id, and an old callback cannot overwrite a newly scheduled rule.
private data class FlowSlot(val project:String,val id:String,val schedule:FlowSchedule,
    val job:Int,val due:Long,val claimed:Boolean=false) {
    fun encode()=JSONObject().put("project",project).put("id",id).put("rule",schedule.encode())
        .put("job",job).put("due",due).put("claimed",claimed).toString()
}

private fun slot(raw:String?):FlowSlot? {
    if(raw==null)return null
    return runCatching {
        val row=JSONObject(raw)
        FlowSlot(row.getString("project"),row.getString("id"),decodeSchedule(row.getString("rule")),
            row.getInt("job"),row.getLong("due"),row.getBoolean("claimed"))
    }.getOrNull()
}

internal object FlowAlarms {
    private const val tag="AideFlowSchedule"
    private const val keyName="flow"
    private fun store(context:Context)=context.getSharedPreferences("workflow.alarms",Context.MODE_PRIVATE)
    private fun jobs(context:Context)=checkNotNull(context.getSystemService(JobScheduler::class.java))
    private fun key(project:String,id:String)="slot.${project.length}.$project.$id"

    data class Status(val registered:Int,val scheduled:Int,val nextDue:Long?)

    fun observe(context:Context,project:String,changed:()->Unit):()->Unit {
        val prefix=key(project,"")
        val prefs=store(context)
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
            if(name==null || name.startsWith(prefix))changed()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return {prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }

    // Read-only. Opening Settings must never reschedule a job or change its due time.
    @Synchronized fun status(context:Context,project:String):Status {
        val slots=store(context).all.mapNotNull { (name,raw) ->
            if(!name.startsWith("slot."))null else slot(raw as? String)?.takeIf {
                it.project==project && it.schedule.kind!="off" && name==key(project,it.id)
            }
        }
        val pending=jobs(context).allPendingJobs.associateBy {it.id}
        val scheduled=slots.filter {pending[it.job]?.extras?.getString(keyName)==key(project,it.id)}
        return Status(slots.size,scheduled.size,scheduled.filterNot {it.claimed}.minOfOrNull {it.due})
    }

    // All changes and claims go through this monitor. No user code or model
    // request runs under the monitor. Callers perform disk and binder work on IO.
    @Synchronized fun sync(context:Context,project:String,id:String,schedule:FlowSchedule){
        val key=key(project,id)
        val prefs=store(context)
        val old=slot(prefs.getString(key,null))
        if(schedule.kind=="off"){
            if(old!=null){
                check(prefs.edit().remove(key).commit()){"未能关闭定时运行"}
                jobs(context).cancel(old.job)
            }
            return
        }
        val same=old?.takeIf {it.schedule==schedule}
        if(same!=null && jobs(context).getPendingJob(same.job)!=null)return
        val due=same?.takeUnless { it.claimed }?.due ?: schedule.nextTime(System.currentTimeMillis())
        arm(context,FlowSlot(project,id,schedule,0,due))
        if(old!=null)jobs(context).cancel(old.job)
    }

    // Local work must still run offline. A cloud turn waits for connectivity
    // instead of firing once in airplane mode and losing its slot.
    private fun online(context:Context):Boolean {
        val prefs=context.getSharedPreferences("studio",0)
        val selected=prefs.getString("chatModel",prefs.getString("model",null)).orEmpty()
        return selected.isNotBlank() && selected!=offlineModel && !prefs.getString("url","").isNullOrBlank()
    }

    private fun arm(context:Context,next:FlowSlot){
        val key=key(next.project,next.id)
        val prefs=store(context)
        val scheduler=jobs(context)
        var number=prefs.getInt("sequence",1_000_000)
        while(scheduler.getPendingJob(number)!=null)number++
        val delay=(next.due-System.currentTimeMillis()).coerceAtLeast(1)
        val task=JobInfo.Builder(number,ComponentName(context,FlowJobService::class.java))
            .setExtras(PersistableBundle().apply {putString(keyName,key)})
            .setPersisted(true).setMinimumLatency(delay)
            .apply {
                if(online(context))setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                // A calendar time is user-facing. Keep a short batching window
                // there, while interval work can still share a later wakeup.
                setOverrideDeadline(delay+if(next.schedule.kind=="interval")300_000L else 45_000L)
            }
            .setBackoffCriteria(60_000L,JobInfo.BACKOFF_POLICY_LINEAR).build()
        check(scheduler.schedule(task)==JobScheduler.RESULT_SUCCESS){"系统暂时无法安排工作流，请稍后重试"}
        if(!prefs.edit().putInt("sequence",number+1).putString(key,next.copy(job=number,claimed=false).encode()).commit()){
            scheduler.cancel(number)
            error("未能保存定时规则")
        }
    }

    @Synchronized fun restore(context:Context,clockChanged:Boolean=false){
        val prefs=store(context)
        val entries=prefs.all
        if(entries.size<=1)return
        val pending=jobs(context).allPendingJobs.associateBy {it.id}
        val online=online(context)
        for((key,raw) in entries){
            if(!key.startsWith("slot."))continue
            val old=slot(raw as? String) ?: continue
            // Avoid parsing the saved DSL and previous report on every launch.
            val scheduled=pending[old.job]
            val changed=scheduled!=null && !old.claimed && (scheduled.requiredNetwork!=null)!=online
            if(scheduled!=null && !changed && (!clockChanged || old.claimed || old.schedule.kind=="interval"))continue
            runCatching {
                if(old.schedule.kind=="off" || FlowShelf(context,old.project).get(old.id)?.schedule!=old.schedule){
                    sync(context,old.project,old.id,FlowSchedule())
                } else if(clockChanged && !old.claimed && old.schedule.kind!="interval"){
                    arm(context,old.copy(due=old.schedule.nextTime(System.currentTimeMillis())))
                    jobs(context).cancel(old.job)
                } else if(changed){
                    arm(context,old)
                    jobs(context).cancel(old.job)
                } else if(old.job !in pending){
                    sync(context,old.project,old.id,old.schedule)
                }
            }.onFailure { Log.w(tag,"Could not restore a scheduled workflow",it) }
        }
    }

    @Synchronized private fun claim(context:Context,key:String,jobId:Int):FlowSlot? {
        val prefs=store(context)
        val live=slot(prefs.getString(key,null))?.takeIf {it.job==jobId} ?: return null
        // If Android stopped a partially completed turn, never replay its
        // previous tool calls on redelivery. Advance to the next interval.
        if(!live.claimed)check(prefs.edit().putString(key,live.copy(claimed=true).encode()).commit())
        return live
    }

    @Synchronized private fun finish(context:Context,key:String,live:FlowSlot,busy:Boolean):Boolean {
        val prefs=store(context)
        if(slot(prefs.getString(key,null))?.job!=live.job)return false
        if(live.schedule.kind=="off" || FlowShelf(context,live.project).get(live.id)?.schedule!=live.schedule){
            check(prefs.edit().remove(key).commit())
        } else if(busy) {
            check(prefs.edit().putString(key,live.copy(claimed=false).encode()).commit())
            return true
        } else {
            val due=live.schedule.nextTime(System.currentTimeMillis(),previous=live.due)
            arm(context,live.copy(due=due))
        }
        return false
    }

    suspend fun deliver(context:Context,params:JobParameters):Boolean {
        val key=params.extras.getString(keyName) ?: return false
        val live=claim(context,key,params.jobId) ?: return false
        currentCoroutineContext().ensureActive()
        // Deadline delivery may ignore the network constraint. Back off before
        // sending anything, never past a tool which could have had side effects.
        val deferred=!live.claimed && online(context) &&
            context.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork==null
        val busy=deferred || !live.claimed && !runTimedFlow(context,live.project,live.id,live.schedule)
        currentCoroutineContext().ensureActive()
        return finish(context,key,live,busy)
    }
}

class FlowJobService:JobService(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val running=mutableMapOf<Int,Job>()

    override fun onStartJob(params:JobParameters):Boolean {
        val worker=scope.launch(start=CoroutineStart.LAZY){
            val retry=try{
                withContext(Dispatchers.IO){FlowAlarms.deliver(applicationContext,params)}
            } catch(e:CancellationException){
                ensureActive()
                true
            } catch(e:Exception){
                Log.w("AideFlowSchedule","Scheduled workflow interrupted",e)
                true
            }
            running.remove(params.jobId)
            jobFinished(params,retry)
        }
        running[params.jobId]=worker
        worker.start()
        return true
    }

    override fun onStopJob(params:JobParameters):Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }
    override fun onDestroy(){
        scope.cancel()
        super.onDestroy()
    }
}

class FlowClockReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        val clockChanged=when(intent.action){
            Intent.ACTION_TIME_CHANGED,Intent.ACTION_TIMEZONE_CHANGED -> true
            Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED -> false
            else -> return
        }
        val result=goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try{ FlowAlarms.restore(context.applicationContext,clockChanged) }
            catch(e:Exception){ Log.w("AideFlowSchedule","Could not restore workflow alarms",e) }
            finally{ result.finish() }
        }
    }
}
