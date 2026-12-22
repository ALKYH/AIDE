package com.alky.aide

import org.json.JSONObject

/** The latest request, never the cumulative bill for a conversation. */
internal data class ContextUsage(val used:Long,val capacity:Long?=null,val estimated:Boolean=false){
    val fraction:Float? get()=capacity?.takeIf {it>0}?.let {(used.toFloat()/it).coerceIn(0f,1f)}
    val label:String get()=buildString {
        if(estimated)append("约 ")
        append(used)
        if(capacity!=null)append(" / $capacity")
        append(" tokens")
    }
}

internal fun windowKey(endpoint:String,model:String)="window."+chatDigest(endpoint+":"+model)

internal fun JSONObject.windowTokens():Long? {
    for(key in listOf("modelContextWindow","context_window","context_length","max_context_length","contextWindow")){
        val n=optLong(key,-1)
        if(n>0)return n
    }
    return null
}

internal fun nativeUsage(data:JSONObject):ContextUsage?{
    val usage=data.optJSONObject("usage") ?: return null
    val input=usage.optLong("prompt_tokens",usage.optLong("input_tokens",-1))
    val output=usage.optLong("completion_tokens",usage.optLong("output_tokens",0))
    val total=usage.optLong("total_tokens",if(input>=0)input+output else -1)
    if(total<0)return null
    return ContextUsage(total,usage.windowTokens() ?: data.windowTokens())
}
