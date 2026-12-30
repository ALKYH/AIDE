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
    val job:Int,val due:Long,val claimed:Boolean=false,val stamp:String="",
    val secret:String="",val seen:List<String> = emptyList(),val again:Boolean=false,val problem:String="") {
    fun encode()=JSONObject().put("project",project).put("id",id).put("rule",schedule.encode())
        .put("job",job).put("due",due).put("claimed",claimed).put("stamp",stamp)
        .put("secret",secret).put("seen",seen.joinToString(",")).put("again",again)
        .put("problem",problem).toString()
}

private fun slot(raw:String?):FlowSlot? {
    if(raw==null)return null
    return runCatching {
        val row=JSONObject(raw)
        FlowSlot(row.getString("project"),row.getString("id"),decodeSchedule(row.getString("rule")),
            row.getInt("job"),row.getLong("due"),row.getBoolean("claimed"),row.optString("stamp",""),
            row.optString("secret",""),row.optString("seen","").split(',').filter {it.isNotEmpty()},
            row.optBoolean("again",false),row.optString("problem",""))
    }.getOrNull()
}

internal object FlowAlarms {
    private const val tag="AideFlowSchedule"
    private const val keyName="flow"
    private fun store(context:Context)=context.getSharedPreferences("workflow.alarms",Context.MODE_PRIVATE)
    private fun jobs(context:Context)=checkNotNull(context.getSystemService(JobScheduler::class.java))
    private fun key(project:String,id:String)="slot.${project.length}.$project.$id"

    data class Status(val registered:Int,val scheduled:Int,val nextDue:Long?,val waitingForEvent:Int)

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
        val rules=all(context).filter {it.project==project && it.schedule.scheduled}
        val waiting=rules.count {it.schedule.passive && it.job==0}
        val slots=rules.filter {it.job>0}
        if(slots.isEmpty())return Status(0,0,null,waiting)
        val pending=jobs(context).allPendingJobs.associateBy {it.id}
        val scheduled=slots.filter {pending[it.job]?.extras?.getString(keyName)==key(project,it.id)}
        return Status(slots.size,scheduled.size,scheduled.filterNot {it.claimed}.minOfOrNull {it.due},waiting)
    }

    internal fun notes(context:Context,project:String,id:String):String {
        val current=slot(store(context).getString(key(project,id),null)) ?: return ""
        if(current.problem.isNotEmpty())return workError(current.problem)
        return when{
            current.claimed -> uiString(R.string.work_started)
            current.schedule.passive && current.job==0 -> uiString(R.string.work_waiting_for_an_event)
            else -> uiString(R.string.work_schedule_next)+java.time.Instant.ofEpochMilli(current.due).atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern(uiString(R.string.work_schedule_date_pattern),AppLanguages.current().configuration.locales[0]))
        }
    }

    fun sync(context:Context,project:String,id:String,schedule:FlowSchedule){
        require(validFlowKey(project,id))
        val key=key(project,id)
        val prefs=store(context)
        if(!schedule.scheduled){
            synchronized(this){
                val old=slot(prefs.getString(key,null))
                check(prefs.edit().remove(key).commit()){"未能关闭工作流触发"}
                if(old!=null && old.job>0)jobs(context).cancel(old.job)
                if(old?.schedule?.passive==true)configureReceivers(context)
            }
            return
        }
        val previous=slot(prefs.getString(key,null))
        val same=previous?.takeIf {it.schedule==schedule}
        if(same!=null && (same.job==0 || jobs(context).getPendingJob(same.job)!=null)){
            if(schedule.passive)configureReceivers(context)
            return
        }
        // File checks (notably JGit status) must not block approvals or other alarms.
        val initial=if(schedule.sampled)same?.stamp ?: schedule.sample(context,project) else ""
        synchronized(this){
            val old=slot(prefs.getString(key,null))
            check(previous==old){"触发规则已改变，请重新设置"}
            if(schedule.passive){
                if(same!=null)arm(context,same)
                else{
                    val secret=if(schedule.kind=="hook")ByteArray(32).apply {java.security.SecureRandom().nextBytes(this)}.toHexString() else ""
                    val idle=FlowSlot(project,id,schedule,0,0,secret=secret)
                    check(prefs.edit().putString(key,idle.encode()).commit()){"未能登记事件"}
                }
            }else{
                val due=same?.takeUnless {it.claimed}?.due ?: schedule.nextTime(System.currentTimeMillis())
                arm(context,FlowSlot(project,id,schedule,0,due,stamp=initial))
            }
            if(old!=null && old.job>0)jobs(context).cancel(old.job)
            if(schedule.passive || old?.schedule?.passive==true)configureReceivers(context)
        }
    }

    // Both exported receivers are disabled by default. Deleting one rule must
    // leave a receiver enabled if another project still has a subscriber.
    @Synchronized private fun configureReceivers(context:Context){
        val manager=context.packageManager
        val slots=all(context)
        fun enable(receiver:Class<out BroadcastReceiver>,subscribed:Boolean){
            val component=ComponentName(context,receiver)
            val next=if(subscribed)android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            if(manager.getComponentEnabledSetting(component)!=next)manager.setComponentEnabledSetting(
                component,next,android.content.pm.PackageManager.DONT_KILL_APP)
        }
        enable(WorkflowBluetoothReceiver::class.java,slots.any {it.schedule.kind=="device" && it.schedule.passive})
        enable(WorkflowSignalReceiver::class.java,slots.any {it.schedule.kind=="hook" && it.schedule.event=="intent"})
    }

    // A directory stamp may contain up to 1024 pairs. Reuse unchanged records
    // across signal deliveries instead of repeatedly decoding every stamp in the app.
    private val records=mutableMapOf<String,Pair<String,FlowSlot>>()
    @Synchronized private fun all(context:Context):List<FlowSlot> {
        val rows=store(context).all
        records.keys.retainAll(rows.keys)
        return rows.mapNotNull {(name,value)->
            if(!name.startsWith("slot.") || value !is String)return@mapNotNull null
            records[name]?.takeIf {it.first==value}?.let {return@mapNotNull it.second}
            slot(value)?.takeIf {name==key(it.project,it.id)}?.also {records[name]=value to it}
        }
    }

    internal fun subscribed(context:Context):Set<Pair<String,String>> = all(context).mapTo(mutableSetOf()){
        it.schedule.kind to it.schedule.event
    }

    internal fun observeAll(context:Context,changed:()->Unit):()->Unit {
        val prefs=store(context)
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener {_,name->
            if(name==null || name.startsWith("slot."))changed()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return {prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }

    internal fun secret(context:Context,project:String,id:String):String =
        slot(store(context).getString(key(project,id),null))?.secret.orEmpty()

    // Event delivery receives identifiers only. Neither the request body nor untrusted
    // text from a notification, intent or webhook ever becomes a workflow instruction.
    @Synchronized internal fun signal(context:Context,kind:String,event:String,identity:String,
        project:String="",thread:String="",credential:String=""):Int {
        require(identity.length in 1..512)
        val digest=eventDigest(identity)
        var accepted=0
        for(old in all(context)){
            val rule=old.schedule
            if(!rule.passive || rule.kind!=kind || rule.event!=event)continue
            when(kind){
                "chat" -> if(project!=old.project || thread!=rule.source)continue
                "hook" -> {
                    if(old.secret.length!=64 || credential.length!=64)continue
                    val expected=if(event=="webhook")webhookSignature(old.secret,identity) else old.secret
                    if(!java.security.MessageDigest.isEqual(expected.toByteArray(),credential.toByteArray()))continue
                }
                "device" -> Unit
                else -> continue
            }
            if(FlowShelf(context,old.project).get(old.id)?.schedule!=rule)continue
            if(digest in old.seen){accepted++;continue}
            val next=old.copy(seen=(old.seen+digest).takeLast(64),again=old.claimed || old.again)
            if(old.job==0 || !old.claimed && jobs(context).getPendingJob(old.job)==null){
                arm(context,next.copy(due=System.currentTimeMillis()+1500))
            }else{
                check(store(context).edit().putString(key(old.project,old.id),next.encode()).commit())
            }
            accepted++
        }
        return accepted
    }

    // Coalesce repeated OS broadcasts into a single early re-check of the observable
    // state. A process that missed the broadcast will still sample on its normal job.
    @Synchronized internal fun refreshDevice(context:Context,power:Boolean){
        val due=System.currentTimeMillis()+3000
        for(old in all(context)){
            val rule=old.schedule
            if(rule.kind!="device" || !rule.sampled || old.claimed || old.due<=due ||
                (rule.event=="charge" || rule.event=="unplug")!=power)continue
            arm(context,old.copy(due=due))
            jobs(context).cancel(old.job)
        }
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
        if(!prefs.edit().putInt("sequence",number+1).putString(key,next.copy(job=number).encode()).commit()){
            scheduler.cancel(number)
            error("未能保存定时规则")
        }
    }

    @Synchronized fun restore(context:Context,clockChanged:Boolean=false){
        val prefs=store(context)
        val entries=prefs.all
        if(entries.isEmpty()){
            configureReceivers(context)
            return
        }
        val pending=jobs(context).allPendingJobs.associateBy {it.id}
        val online=online(context)
        for((key,raw) in entries){
            if(!key.startsWith("slot."))continue
            val old=slot(raw as? String) ?: continue
            // If the process was stopped between updating alarm storage and
            // saving the workflow, discard the stale receiver and revoke its key.
            if(old.schedule.passive){
                val rawRule=FlowShelf(context,old.project).store.getString("item."+old.id,null)
                val rule=rawRule?.let {runCatching {decodeSchedule(JSONObject(it).getString("schedule"))}.getOrNull()}
                if(rule!=old.schedule){
                    sync(context,old.project,old.id,FlowSchedule())
                    continue
                }
                if(old.job==0)continue
            }
            val scheduled=pending[old.job]
            val changed=scheduled!=null && !old.claimed && (scheduled.requiredNetwork!=null)!=online
            if(scheduled!=null && !changed && (!clockChanged || old.claimed || !old.schedule.calendar))continue
            runCatching {
                if(!old.schedule.scheduled || FlowShelf(context,old.project).get(old.id)?.schedule!=old.schedule){
                    sync(context,old.project,old.id,FlowSchedule())
                } else if(clockChanged && !old.claimed && old.schedule.calendar){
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
        configureReceivers(context)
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
        val saved=slot(prefs.getString(key,null))?.takeIf {it.job==live.job} ?: return false
        if(!live.schedule.scheduled || FlowShelf(context,live.project).get(live.id)?.schedule!=live.schedule){
            check(prefs.edit().remove(key).commit())
            if(live.schedule.passive)configureReceivers(context)
        } else if(busy) {
            check(prefs.edit().putString(key,saved.copy(claimed=false,again=false).encode()).commit())
            return true
        } else if(live.schedule.passive){
            val idle=saved.copy(job=0,due=0,again=false,claimed=false)
            if(saved.again)arm(context,idle.copy(due=System.currentTimeMillis()+1500))
            else check(prefs.edit().putString(key,idle.encode()).commit())
        } else {
            val due=live.schedule.nextTime(System.currentTimeMillis(),previous=live.due)
            arm(context,live.copy(due=due,claimed=false))
        }
        return false
    }

    suspend fun deliver(context:Context,params:JobParameters):Boolean {
        val key=params.extras.getString(keyName) ?: return false
        val live=claim(context,key,params.jobId) ?: return false
        currentCoroutineContext().ensureActive()
        if(!live.schedule.scheduled || FlowShelf(context,live.project).get(live.id)?.schedule!=live.schedule)
            return finish(context,key,live,false)
        // Deadline delivery may ignore the network constraint. Back off before
        // sending anything, never past a tool which could have had side effects.
        val deferred=!live.claimed && online(context) &&
            context.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork==null
        val watching=live.schedule.sampled
        var problem=""
        fun sample()=runCatching {live.schedule.sample(context,live.project)}.onFailure {
            problem="无法读取监控目标，将在下次调度重试"
        }.getOrNull()
        val stamp=if(watching)sample() else null
        val fire=!watching || stamp!=null && live.schedule.matchesChange(live.stamp,stamp)
        // A lengthy Git scan can race cancelling or replacing a subscription.
        // A rule that was re-created with identical settings has a different job ID.
        if(slot(store(context).getString(key,null))?.job!=live.job)return false
        currentCoroutineContext().ensureActive()
        val busy=fire && (deferred || !live.claimed && !runTimedFlow(context,live.project,live.id,live.schedule))
        // Rebaseline after execution, including changes the flow made to its own inputs.
        val latest=if(watching && !busy && fire)sample() ?: stamp else stamp
        currentCoroutineContext().ensureActive()
        return finish(context,key,if(busy)live else live.copy(stamp=latest ?: live.stamp,problem=problem),busy)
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
