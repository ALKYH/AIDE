package com.alky.aide

import org.json.JSONObject

/** The latest request, never the cumulative bill for a conversation. */
internal data class ContextUsage(val used:Long,val capacity:Long?=null,val estimated:Boolean=false,
    val parts:TokenParts?=null,val counter:Long?=null,val cacheReported:Boolean=false){
    // Absence of a cache report differs from an explicit zero hits.
    val missShare:Float? get(){
        val p=parts ?: return null
        if(estimated || !cacheReported || p.prompt<=0)return null
        return p.input.toFloat()/p.prompt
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

internal fun nativeUsage(data:JSONObject):ContextUsage?=NativeUsageReader().read(data)

/** One response per reader. SSE usage events may repeat totals or send just the missing fields. */
internal class NativeUsageReader {
    private var input:Long?=null
    private var output:Long?=null
    private var hit:Long?=null
    private var miss:Long?=null
    private var reasoning:Long?=null
    private var capacity:Long?=null
    private var total:Long?=null

    fun read(data:JSONObject):ContextUsage? {
        val u=data.optJSONObject("usage") ?: return null
        fun JSONObject.count(key:String)=optLong(key,-1).takeIf {it>=0}
        val prompt=u.count("prompt_tokens") ?: u.count("input_tokens")
        val reply=u.count("completion_tokens") ?: u.count("output_tokens")
        input=prompt ?: input
        output=reply ?: output
        hit=u.optJSONObject("prompt_tokens_details")?.count("cached_tokens")
            ?: u.optJSONObject("input_tokens_details")?.count("cached_tokens")
            ?: u.count("prompt_cache_hit_tokens") ?: u.count("cached_tokens") ?: hit
        miss=u.count("prompt_cache_miss_tokens") ?: miss
        reasoning=u.optJSONObject("completion_tokens_details")?.count("reasoning_tokens")
            ?: u.optJSONObject("output_tokens_details")?.count("reasoning_tokens")
            ?: u.count("reasoning_tokens") ?: reasoning
        capacity=u.windowTokens() ?: data.windowTokens() ?: capacity
        val hits=hit
        val misses=miss
        val sent=input ?: if(hits!=null && misses!=null)hits+misses else null
        val received=output ?: 0L
        val subtotal=sent?.let {it+received}
        val explicit=u.count("total_tokens")
        // Preserve a previously reported total when a late packet supplies just one
        // missing bucket. A newer cumulative count can advance the total on its own.
        total=explicit ?: maxOf(total ?: -1L,subtotal ?: -1L)
        val used=total?.takeIf {it>=0} ?: return null
        val cached=if(sent==null || sent>used)null else
            (hits ?: misses?.let {sent-it})?.takeIf {it in 0..sent && (misses==null || sent-it==misses)}
        val parts=TokenParts.split(used,sent ?: 0,received,cached ?: 0,reasoning ?: 0)
        return ContextUsage(used,capacity,parts=parts.takeIf {it.other!=used},cacheReported=cached!=null)
    }
}
