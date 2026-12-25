package com.alky.aide

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

private const val summaryLimit=8192

// A preamble belongs to the following call, not to the last tool of a turn.
// Keep it out of the transcript, undo offsets and future model context.
internal data class SummaryPart(val progress:Boolean,val body:String)
internal fun encodeParts(parts:List<SummaryPart>)=JSONArray().apply {
    for(part in parts)put(JSONArray().put(part.progress).put(part.body))
}.toString()

internal fun decodeParts(raw:String):List<SummaryPart> = runCatching {
    val array=JSONArray(raw)
    List(array.length()){i->array.getJSONArray(i).let {SummaryPart(it.getBoolean(0),it.getString(1))}}
}.getOrDefault(emptyList())

/** The model's public summary is separate from the answer, tool arguments and prompt history. */
internal class TurnSummary(val thread:String,val offset:Int,val turn:String){
    val text=MutableStateFlow("")
    val waiting=MutableStateFlow(true)
    val streaming=MutableStateFlow(false)
    val progressAt=MutableStateFlow(0L)
    private val buffer=StringBuilder()
    private var itemStart=0
    private val sections=ArrayList<Pair<Int,Boolean>>()
    val parts=MutableStateFlow<List<SummaryPart>>(emptyList())

    private fun publish(){
        val value=buffer.toString().trim()
        text.value=value
        parts.value=if(value.isEmpty())emptyList()
            else if(sections.size==1)listOf(SummaryPart(sections.first().second,value))
            else sections.mapIndexedNotNull {i,(start,progress)->
            val end=sections.getOrNull(i+1)?.first ?: buffer.length
            buffer.substring(start,end).trim().takeIf {it.isNotBlank()}?.let {SummaryPart(progress,it)}
        }
    }

    @Synchronized fun takePrelude():List<SummaryPart>{
        if(waiting.value || buffer.isEmpty())return emptyList()
        val captured=parts.value
        buffer.clear()
        sections.clear()
        item=null
        itemStart=0
        lastPart=-1
        published=0L
        progressAt.value=0L
        text.value=""
        parts.value=emptyList()
        return captured
    }
    private var item:String?=null
    private var lastPart=-1
    private var published=0L

    @Synchronized fun nextRequest(){
        item=null
        published=0L
        streaming.value=false
        waiting.value=true
    }
    @Synchronized fun append(id:String,index:Int,delta:String,complete:Boolean=false){
        if(delta.isEmpty() || (complete && delta.isBlank()))return
        if(item!=id){
            if(buffer.isNotEmpty())buffer.append('\n')
            itemStart=buffer.length
            val isProgress=id=="progress" || id.startsWith("progress:")
            if(sections.lastOrNull()?.second!=isProgress){
                if(sections.size==32)sections.removeAt(1)
                sections.add(itemStart to isProgress)
            }
            item=id
            lastPart=-1
        }
        if(complete)buffer.setLength(itemStart)
        else if(lastPart>=0 && lastPart!=index)buffer.append('\n')
        lastPart=index
        buffer.append(delta.takeLast(summaryLimit))
        if(buffer.length>summaryLimit){
            var drop=buffer.length-summaryLimit
            if(buffer[drop].isLowSurrogate())drop++
            buffer.delete(0,drop)
            while(sections.size>1 && sections[1].first<=drop)sections.removeAt(0)
            for(i in sections.indices)sections[i]=(sections[i].first-drop).coerceAtLeast(0) to sections[i].second
            itemStart=(itemStart-drop).coerceAtLeast(0)
        }
        val now=System.nanoTime()
        // A complete progress note and its tool call can arrive on the same
        // frame. Let the UI briefly show it even after the tool takes over.
        if(complete && (id=="progress" || id.startsWith("progress:")))progressAt.value=now
        if(complete || published==0L || now-published>=60_000_000L){
            publish()
            published=now
            waiting.value=true
            streaming.value=true
        }
    }
    @Synchronized fun flush():String {
        publish()
        waiting.value=false
        streaming.value=false
        return text.value
    }

    fun native(part:JSONObject):Boolean {
        val value=part.opt("reasoning_summary")
        if(value is String && value.isNotEmpty()){
            append("native",0,value)
            return true
        }
        val parts=value as? JSONArray ?: part.optJSONArray("reasoning_details")
        var changed=false
        if(parts!=null)for(i in 0 until minOf(64,parts.length())){
            val detail=parts.optJSONObject(i) ?: continue
            val summary=when(detail.optString("type")){
                "reasoning.summary"->detail.opt("summary")
                "summary_text"->detail.opt("text")
                else->null
            }
            if(summary is String && summary.isNotEmpty()){
                append("native",detail.optInt("index",i),summary)
                changed=true
            }
        }
        // Some Chat Completions services expose display text separately from
        // the answer. Prefer the structured summary when the same event has both.
        if(!changed){
            val segment=part.opt("reasoning_content") as? String ?: part.opt("reasoning") as? String
            if(!segment.isNullOrEmpty()){
                append("native",0,segment)
                changed=true
            }
        }
        return changed
    }

    fun codexCompleted(item:JSONObject){
        val parts=item.optJSONArray("summary") ?: return
        val lines=buildString {
            for(i in 0 until minOf(parts.length(),64)){
                val line=when(val part=parts.opt(i)){
                    is String->part
                    is JSONObject->if(part.optString("type")=="summary_text")part.optString("text") else continue
                    else->continue
                }
                if(isNotEmpty())append('\n')
                append(line.take(summaryLimit-length))
                if(length>=summaryLimit)break
            }
        }
        append(item.optString("id"),0,lines,true)
    }
}
