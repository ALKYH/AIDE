package com.alky.aide

import org.json.JSONObject

/** The latest request, never the cumulative bill for a conversation. */
internal data class ContextUsage(val used:Long,val capacity:Long?=null,val estimated:Boolean=false,
    val parts:TokenParts?=null,val counter:Long?=null,val cacheReported:Boolean=false){
    // Absence of a cache report differs from an explicit zero hits.
    val missShare:Float? get(){
        val p=parts ?: return null
        if(estimated || !cacheReported || p.input+p.cached<=0)return null
        return p.input.toFloat()/(p.input+p.cached)
    }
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
    val hit=usage.optJSONObject("prompt_tokens_details")?.optLong("cached_tokens",-1)?.takeIf {it>=0}
        ?: usage.optJSONObject("input_tokens_details")?.optLong("cached_tokens",-1)?.takeIf {it>=0}
        ?: usage.optLong("prompt_cache_hit_tokens",-1).takeIf {it>=0}
    val miss=usage.optLong("prompt_cache_miss_tokens",-1).takeIf {it>=0}
    val cached=hit ?: miss?.takeIf {it<=input}?.let {input-it}
    val reported=cached!=null && cached in 0..input && input<=total && (miss==null || input-cached==miss)
    val reasoning=(usage.optJSONObject("completion_tokens_details") ?: usage.optJSONObject("output_tokens_details"))
        ?.optLong("reasoning_tokens") ?: usage.optLong("reasoning_tokens")
    val parts=TokenParts.split(total,input,output,cached ?: 0,reasoning)
    return ContextUsage(total,usage.windowTokens() ?: data.windowTokens(),parts=parts.takeIf {it.other!=total},
        cacheReported=reported)
}
