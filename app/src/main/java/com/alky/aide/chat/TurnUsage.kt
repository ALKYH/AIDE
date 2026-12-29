package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

/** Disjoint buckets. Cache hits are part of input, reasoning is part of output. */
internal data class TokenParts(
    val input:Long=0, val cached:Long=0, val output:Long=0, val reasoning:Long=0, val other:Long=0
){
    val prompt get()=input+cached
    val completion get()=output+reasoning
    val total get()=prompt+completion+other
    operator fun plus(b:TokenParts)=TokenParts(input+b.input,cached+b.cached,output+b.output,
        reasoning+b.reasoning,other+b.other)

    companion object {
        fun split(total:Long,input:Long,output:Long,cached:Long,reasoning:Long):TokenParts {
            val prompt=input.coerceIn(0,total)
            val completion=output.coerceIn(0,total-prompt)
            val hit=cached.coerceIn(0,prompt)
            val thought=reasoning.coerceIn(0,completion)
            return TokenParts(prompt-hit,hit,completion-thought,thought,total-prompt-completion)
        }
    }
}

internal fun codexUsage(usage:JSONObject):ContextUsage? {
    val last=usage.optJSONObject("last") ?: return null
    val total=last.optLong("totalTokens",-1).takeIf {it>=0} ?: return null
    val input=last.optLong("inputTokens")
    val cached=last.optLong("cachedInputTokens",-1)
    val parts=TokenParts.split(total,input,last.optLong("outputTokens"),cached,last.optLong("reasoningOutputTokens"))
    return ContextUsage(total,usage.windowTokens(),parts=parts.takeIf {it.other!=total},
        counter=usage.optJSONObject("total")?.optLong("totalTokens",-1)?.takeIf {it>=0},
        cacheReported=cached in 0..input && input<=total)
}

/** The denominator only includes inputs for which the server actually reported cache usage. */
internal data class CacheCoverage(val input:Long=0,val hits:Long=0,val partial:Boolean=false) {
    val rate get()=if(input>0)hits.toDouble()/input else null
    operator fun plus(b:CacheCoverage)=CacheCoverage(input+b.input,hits+b.hits,partial || b.partial)

    companion object {
        fun from(request:ContextUsage):CacheCoverage {
            val p=request.parts
            if(p==null || request.estimated || !request.cacheReported)return CacheCoverage(partial=true)
            return CacheCoverage(p.prompt,p.cached)
        }
    }
}

internal data class TurnUsage(val parts:TokenParts, val last:ContextUsage, val estimated:Boolean,
    val coverage:CacheCoverage=CacheCoverage.from(last)) {
    // Store numbers only. No prompt, model URL or session identifiers.
    fun encode():String=with(parts){
        JSONArray().put(input).put(cached).put(output).put(reasoning).put(other)
            .put(last.used).put(last.capacity ?: 0L).put(last.estimated).put(estimated)
            .put(coverage.input).put(coverage.hits).put(coverage.partial).toString()
    }

    companion object {
        fun decode(text:String?):TurnUsage? {
            if(text==null)return null
            return runCatching {
                val data=JSONArray(text)
                fun count(i:Int)=data.getLong(i).also {require(it>=0)}
                val parts=TokenParts(count(0),count(1),count(2),count(3),count(4))
                val last=ContextUsage(count(5),count(6).takeIf {it>0},data.getBoolean(7))
                require(last.used<=parts.total)
                // Legacy records saved the hit count but omitted the reporting status.
                val coverage=if(data.length()==9)CacheCoverage(partial=true) else
                    CacheCoverage(count(9),count(10),data.getBoolean(11))
                require(coverage.input<=parts.prompt && coverage.hits<=minOf(coverage.input,parts.cached))
                TurnUsage(parts,last,data.getBoolean(8),coverage)
            }.getOrNull()
        }
    }
}

/** One accumulator per user turn, including all model requests after tool results. */
internal class TurnMeter(private val capacity:Long?,private val save:(TurnUsage)->Unit) {
    private var sum=TokenParts()
    private var coverage=CacheCoverage()
    private var estimated=false
    private var previous:Long?=null

    fun record(value:ContextUsage) {
        // The Codex counter includes the entire remote thread, even after resume.
        // Count the first request only. Replayed notifications are not new costs.
        val prior=previous
        val counter=value.counter
        if(counter!=null && counter==prior)return
        previous=counter
        val delta=if(prior!=null && counter!=null && counter>prior)counter-prior else value.used
        val parts=value.parts ?: TokenParts(other=value.used)
        sum+=parts.copy(other=parts.other+(delta-value.used).coerceAtLeast(0))
        estimated=estimated || value.estimated
        coverage+=CacheCoverage.from(value)
        if(delta>value.used)coverage=coverage.copy(partial=true)
        save(TurnUsage(sum,value.copy(capacity=value.capacity ?: capacity),estimated,coverage))
    }
}
