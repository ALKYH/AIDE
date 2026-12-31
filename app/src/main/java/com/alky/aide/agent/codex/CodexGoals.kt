package com.alky.aide

import org.json.JSONObject

internal class CodexRpcFailure(val code:Int,message:String):IllegalStateException(message){
    val missingThread get()=code in setOf(-32600,-32602,-32001) &&
        listOf("no rollout found","thread not found","could not find thread","unknown thread id")
            .any {message.orEmpty().contains(it,ignoreCase=true)}
    val goalUnsupported get()=code == -32601 || message?.contains("goals feature is disabled",true)==true
}

/** A stopped Android service has no live thread. Use the local app server's persisted goal
 * endpoint directly. Never resume a thread or start an inference for a management action. */
internal data class GoalMutation(val previous:ChatGoal,val next:ChatGoal?){
    fun apply(request:(String,JSONObject)->JSONObject){
        val thread=previous.nativeThread
        require(thread.isNotBlank())
        val params=JSONObject().put("threadId",thread)
        val stored=request("thread/goal/get",params).optJSONObject("goal") ?: return
        check(stored.optString("threadId")==thread && stored.optString("objective")==previous.objective){"目标存档已变化"}
        params.put("origin","user")
        if(next==null || previous.objective!=next.objective){
            check(request("thread/goal/clear",params).optBoolean("cleared")){"Codex 未确认清除目标"}
        } else {
            require(next.status!=GoalStatus.Active)
            params.put("status",next.status.wire)
            if(next.budget!=previous.budget)params.put("tokenBudget",next.budget ?: JSONObject.NULL)
            val updated=request("thread/goal/set",params).getJSONObject("goal")
            check(updated.optString("threadId")==thread && updated.optString("status")==next.status.wire){"Codex 未确认目标状态"}
        }
    }
}

/** One active RPC stream per user request. Only the Rust server creates continuation turns. */
internal class CodexGoals(private val run:GoalRun,private val thread:String,
    private val request:(String,JSONObject)->JSONObject){
    private fun params()=JSONObject().put("threadId",thread)
    private var lastSent=""
    fun activate():Boolean{
        val current=run.current
        val config=params().put("origin","user").put("objective",current.objective).put("status","active")
        val remote=try {
            val old=if(current.nativeThread==thread)request("thread/goal/get",params()).optJSONObject("goal") else null
            val known=old?.takeIf {it.optString("objective")==current.objective}?.optLong("tokensUsed") ?: 0
            config.put("tokenBudget",current.budget?.let {it-(current.used-known).coerceAtLeast(0L)} ?: JSONObject.NULL)
            request("thread/goal/set",config).getJSONObject("goal")
        }catch(e:CodexRpcFailure){
            if(e.goalUnsupported)return false
            throw e
        }
        check(remote.optString("threadId")==thread && remote.optString("objective")==current.objective){"Codex 返回了其他目标"}
        run.attach(thread,remote.optLong("tokensUsed"))
        run.sync(remote)
        lastSent=remote.getString("status")
        return true
    }
    fun observe(goal:JSONObject){
        if(goal.optString("threadId")!=thread || goal.optString("objective")!=run.current.objective)return
        run.sync(goal)
        if(goal.optString("status")!="active")lastSent=goal.optString("status")
    }
    private var cleared=false
    fun onClear(){
        cleared=true
        run.pause("引擎目标已清除")
    }
    fun stopIfNeeded(){
        val status=run.current.status
        if(cleared || !run.native || run.active || status.wire==lastSent)return
        val goal=request("thread/goal/set",params().put("origin","automatic").put("status",status.wire)).getJSONObject("goal")
        check(goal.optString("status")==status.wire && goal.optString("threadId")==thread){"Codex 未确认目标状态"}
        observe(goal)
    }
    fun continueNative():Boolean{
        if(cleared || !run.native)return false
        val state=request("thread/goal/get",params()).optJSONObject("goal")
        if(state==null){onClear();return false}
        check(state.optString("threadId")==thread && state.optString("objective")==run.current.objective){"目标存档已变化"}
        observe(state)
        if(run.continueAfterReply())return true
        stopIfNeeded()
        return false
    }
}
