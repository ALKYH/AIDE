package com.alky.aide

import java.io.Reader
import java.io.FilterReader
import org.json.JSONArray
import org.json.JSONObject

// Complete tool arguments before handing anything to the existing tool dispatcher.
internal fun readChatEvents(source:Reader,onText:(String)->Unit):JSONObject =
    readChatEvents(source,onText) {}

internal fun readChatEvents(source:Reader,onText:(String)->Unit,onUsage:(ContextUsage)->Unit):JSONObject {
    // Bound reads before readLine allocates an entire malformed, unterminated event.
    val reader=object:FilterReader(source){
        private var remaining=2*1024*1024
        override fun read(buffer:CharArray,offset:Int,length:Int):Int{
            val read=super.read(buffer,offset,minOf(length,remaining+1))
            if(read>0)remaining-=read
            require(remaining>=0){"模型响应过长"}
            return read
        }
    }.buffered()
    data class Call(var id:String="",val name:StringBuilder=StringBuilder(),val arguments:StringBuilder=StringBuilder())
    val calls=sortedMapOf<Int,Call>()
    val text=StringBuilder()
    val event=StringBuilder()
    var finished=false
    var done=false
    var published=0
    var lastPublish=0L
    fun consume(){
        val payload=event.toString().trim()
        event.setLength(0)
        if(payload.isEmpty())return
        if(payload=="[DONE]"){done=true;return}
        val json=JSONObject(payload)
        check(!json.has("error")){"模型返回流错误"}
        nativeUsage(json)?.let(onUsage)
        val choices=json.optJSONArray("choices") ?: return
        val choice=(0 until choices.length()).map {choices.getJSONObject(it)}.firstOrNull {it.optInt("index",0)==0} ?: return
        val delta=choice.optJSONObject("delta")
        if(delta!=null){
            if(!delta.isNull("content"))text.append(delta.getString("content"))
            val chunks=delta.optJSONArray("tool_calls")
            if(chunks!=null)for(i in 0 until chunks.length()){
                val part=chunks.getJSONObject(i)
                val slot=part.getInt("index")
                require(slot in 0..127){"工具调用序号无效"}
                val call=calls.getOrPut(slot){Call()}
                if(!part.isNull("id"))call.id=part.getString("id")
                part.optJSONObject("function")?.let {fn->
                    if(!fn.isNull("name"))call.name.append(fn.getString("name"))
                    if(!fn.isNull("arguments"))call.arguments.append(fn.getString("arguments"))
                }
            }
        }
        val now=System.nanoTime()
        if(text.length!=published && now-lastPublish>=120_000_000L){
            onText(text.toString());published=text.length;lastPublish=now
        }
        if(!choice.isNull("finish_reason"))finished=true
    }
    while(!done){
        val line=reader.readLine() ?: break
        if(line.isEmpty())consume() else if(line.startsWith("data:")){
            if(event.isNotEmpty())event.append('\n')
            event.append(line.removePrefix("data:").removePrefix(" "))
        }
    }
    if(event.isNotEmpty())consume()
    if(text.length!=published)onText(text.toString())
    check(done || finished){"模型输出中断"}
    return JSONObject().put("role","assistant").apply {
        put("content",if(text.isEmpty() && calls.isNotEmpty())JSONObject.NULL else text.toString())
        if(calls.isNotEmpty())put("tool_calls",JSONArray().apply {
            for(call in calls.values){
                require(call.id.isNotBlank() && call.name.isNotEmpty()){"工具调用不完整"}
                put(JSONObject().put("id",call.id).put("type","function").put("function",
                    JSONObject().put("name",call.name.toString()).put("arguments",call.arguments.toString())))
            }
        })
    }
}
