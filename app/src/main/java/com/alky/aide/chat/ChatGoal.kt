package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

internal const val goalCheckpointTool="checkpoint_goal"
internal const val maxGoalBudget=1_000_000_000L
internal enum class GoalStatus(val label:String,val wire:String) {
    Ready("待启动","paused"), Active("进行中","active"), Paused("已暂停","paused"),
    Blocked("等待处理","blocked"), Limited("预算已用完","budgetLimited"),
    UsageLimited("用量受限","usageLimited"), Complete("已完成","complete");
    val paused get()=this!=Ready && this!=Active && this!=Complete
}

internal data class ChatGoal(
    val objective:String="", val progress:String="", val status:GoalStatus=GoalStatus.Ready,
    val budget:Long?=null, val used:Long=0, val nativeThread:String="", val selected:Boolean=true,
    val reason:String="",val estimated:Boolean=false
){
    val exhausted get()=budget!=null && used>=budget
    val detail get()=listOfNotNull(nativeThread.takeIf {it.isNotBlank()}?.let {offlineText(R.string.chat_native_goal,"Codex 原生目标")},
        if(budget!=null || used>0)(if(estimated)offlineText(R.string.chat_estimated,"约 ") else "")+used+(budget?.let {" / $it"} ?: "")+" tokens" else null,
        reason.takeIf {it.isNotBlank()}?.let(::offlineLabel)).joinToString(" · ")
    fun edit(text:String,limit:Long?):ChatGoal {
        val clean=text.trim()
        require(clean.isNotEmpty() && clean.codePointCount(0,clean.length)<=4000){"目标需要 1 到 4000 个字符"}
        require(limit==null || limit in 1..maxGoalBudget){"Token 预算无效"}
        if(clean!=objective)return ChatGoal(clean,budget=limit)
        val revised=copy(selected=true,budget=limit)
        return revised.copy(status=if(revised.exhausted)GoalStatus.Limited else GoalStatus.Ready,reason="")
    }
    fun encode()=JSONObject().put("objective",objective).put("progress",progress).put("status",status.name)
        .put("budget",budget).put("used",used).put("native",nativeThread).put("selected",selected)
        .put("reason",reason).put("estimated",estimated).toString()
    companion object {
        fun decode(raw:String?):ChatGoal?=if(raw==null)null else runCatching {
            val j=JSONObject(raw)
            val value=ChatGoal(j.getString("objective"),j.optString("progress"),GoalStatus.valueOf(j.getString("status")),
                j.optLong("budget").takeIf {it in 1..maxGoalBudget},j.optLong("used").coerceAtLeast(0),
                j.optString("native"),j.getBoolean("selected"),j.optString("reason"),j.optBoolean("estimated"))
            if(value.status==GoalStatus.Active)value.copy(status=GoalStatus.Paused,reason="上次执行已中断，请确认后继续") else value
        }.getOrNull()
    }
}

/** Project preferences supply the outer namespace. Never copy a goal to a different chat. */
internal class ChatGoals(private val prefs:SharedPreferences,val thread:String) {
    private val key="chat.goal.$thread"
    var current by mutableStateOf(ChatGoal.decode(prefs.getString(key,null)) ?: ChatGoal(selected=false))
        private set
    init {
        if(prefs.contains("agentGoal") || prefs.getString("agentMode","")=="GOAL"){
            val legacy=prefs.getString("agentGoal","").orEmpty().trim()
            val selected=prefs.getString("agentMode","")=="GOAL"
            if(!prefs.contains(key) && (legacy.isNotEmpty() || selected)){
                current=ChatGoal(legacy.take(4000),prefs.getString("agentCheckpoint","").orEmpty(),
                    if(legacy.isBlank())GoalStatus.Ready else GoalStatus.Paused,selected=selected)
            }
            val edit=prefs.edit().remove("agentGoal").remove("agentCheckpoint").putString(key,current.encode())
            if(selected)edit.putString("agentMode",AgentMode.EXECUTE.name)
            edit.apply()
        }
    }
    fun save(value:ChatGoal){
        if(value==current)return
        current=value
        prefs.edit().putString(key,value.encode()).apply()
    }
    fun track(turn:String){
        if(current.objective.isNotBlank())prefs.edit()
            .putString("$key.turn.$turn",chatDigest(current.objective)).apply()
    }
    fun invalidateTurn(turn:String){
        val stamp="$key.turn.$turn"
        val owner=prefs.getString(stamp,null) ?: return
        prefs.edit().remove(stamp).apply()
        if(owner!=chatDigest(current.objective))return
        // Undo invalidates later checks too. Tokens already spent cannot be refunded.
        save(current.copy(progress="",nativeThread="",status=if(current.exhausted)GoalStatus.Limited else GoalStatus.Paused,
            reason="已撤销相关操作，请重新核验进度"))
    }
    fun clear(){
        current=ChatGoal(selected=false)
        prefs.edit().remove(key).apply()
    }
}

/** One user-initiated run. The model cannot change the objective, budget or grants. */
internal class GoalRun(start:ChatGoal,private val changed:(ChatGoal)->Unit) {
    init {require(start.objective.isNotBlank() && !start.exhausted)}
    @Volatile var current=start.copy(status=GoalStatus.Active,reason="")
        private set
    @Volatile var native=false
        private set
    private val initial=start.used
    private var nativeOffset=0L
    private val seen=linkedSetOf<String>()
    private var progressed=false
    private var idle=0
    val active get()=current.status==GoalStatus.Active
    fun begin(){changed(current)}
    private fun update(next:ChatGoal){
        if(next!=current){current=next;changed(next)}
    }
    @Synchronized fun compatibility(){
        update(current.copy(nativeThread="",reason="Codex 旧版引擎 · AIDE 管理目标"))
    }
    @Synchronized fun attach(thread:String,reported:Long){
        native=true
        nativeOffset=(current.used-reported).coerceAtLeast(0L)
        update(current.copy(nativeThread=thread,used=maxOf(current.used,reported)))
    }
    @Synchronized fun account(total:Long,estimated:Boolean){
        if(native)return
        val next=current.copy(used=initial+total.coerceIn(0L,Long.MAX_VALUE-initial),estimated=current.estimated || estimated)
        update(if(next.exhausted && active)next.copy(status=GoalStatus.Limited) else next)
    }
    @Synchronized fun sync(goal:JSONObject){
        if(!native || goal.optString("threadId")!=current.nativeThread || goal.optString("objective")!=current.objective)return
        val status=GoalStatus.entries.firstOrNull {it!=GoalStatus.Ready && it.wire==goal.optString("status")} ?: return
        val used=goal.optLong("tokensUsed").coerceIn(0,Long.MAX_VALUE-nativeOffset)+nativeOffset
        val next=current.copy(used=maxOf(used,current.used))
        // An older queued active notification must not reopen a stopped goal.
        update(next.copy(status=when{
            !active->current.status
            status!=GoalStatus.Active->status
            next.exhausted->GoalStatus.Limited
            else->status
        }))
    }
    @Synchronized fun unverified(why:String){
        if(active || current.status==GoalStatus.Complete)
            update(current.copy(status=GoalStatus.Paused,reason=why,nativeThread=""))
    }
    @Synchronized fun pause(why:String=""){
        if(active)update(current.copy(status=GoalStatus.Paused,reason=why))
    }
    @Synchronized fun checkpoint(args:JSONObject):String{
        check(active){"目标已暂停或结束"}
        val progress=(args.opt("progress") as? String).orEmpty().trim().take(1000)
        val next=(args.opt("next") as? String).orEmpty().trim().take(500)
        val state=when(args.optString("status","active")){
            "active"->GoalStatus.Active
            "blocked"->GoalStatus.Blocked
            "complete"->GoalStatus.Complete
            else->error("目标状态无效")
        }
        require(progress.isNotEmpty()){"请说明已核验的进展或具体阻塞原因"}
        if(state==GoalStatus.Active)require(next.isNotEmpty()){"请给出下一步行动"}
        val record=progress+if(next.isNotBlank() && state!=GoalStatus.Complete)"\n下一步：$next" else ""
        if(state==GoalStatus.Active && (record==current.progress || !seen.add(chatDigest(record)))){
            pause("进度重复，已暂停以避免重复执行")
            return "没有新的进展，已暂停。请总结当前情况，不要重复调用工具。"
        }
        progressed=true
        update(current.copy(progress=record,status=state))
        return if(active)"目标进度已保存，请继续核验下一步。" else "目标"+state.label+"，请汇报结果。"
    }
    @Synchronized fun continueAfterReply():Boolean{
        if(!active)return false
        idle=if(progressed)0 else idle+1
        progressed=false
        if(idle>0 && (!native || idle>1)){
            pause("未收到新的可核验进展")
            return false
        }
        return true
    }
}
