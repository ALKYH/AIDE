package com.alky.aide

import org.json.JSONObject

/** One scope calculation for interactive, detached and scheduled presentations. */
internal class ExecutionPolicy(
    private val policy:ToolReviewPolicy,private val access:ExecutionAccess,
    private val rootVerified:Boolean,private val grants:ConversationGrants?,private val exactScope:Boolean
){
    fun review(name:String,args:JSONObject,automaticMemory:Boolean)=
        policy.evaluate(name,args,access=access,rootVerified=rootVerified,automaticMemory=automaticMemory)
    fun scope(name:String,args:JSONObject,result:ReviewResult):GrantScope?{
        if(!result.canRemember || grants==null)return null
        if(!exactScope)return GrantScope.forCall(name,args,access)
        return args.optString("path").takeIf {it.isNotBlank() && !args.has("output")}?.let {GrantScope(name,access,it)}
    }
    val permittedOutcome get()=when(access){
        ExecutionAccess.Full->ReviewOutcome.Full
        ExecutionAccess.Auto->ReviewOutcome.Auto
        ExecutionAccess.Restricted->ReviewOutcome.Allowed
    }
}
