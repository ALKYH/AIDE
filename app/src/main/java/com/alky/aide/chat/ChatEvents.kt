package com.alky.aide

import java.io.Reader
import java.io.FilterReader
import org.json.JSONArray
import org.json.JSONObject

private const val eventLimit=2*1024*1024
private const val payloadLimit=4*1024*1024
internal const val truncatedReply="模型已达到输出上限，请从断点继续"

// Complete tool arguments before handing anything to the existing tool dispatcher.
internal fun readChatEvents(source:Reader,onText:(String)->Unit):JSONObject =
    readChatEvents(source,onText,{})

internal fun readChatEvents(source:Reader,onText:(String)->Unit,onUsage:(ContextUsage)->Unit,onProgress:()->Unit={},planOnly:Boolean=false,summary:TurnSummary?=null,pulses:TokenPulse?=null):JSONObject {
    // Bound reads before readLine allocates an entire malformed, unterminated event.
    val reader=object:FilterReader(source){
        private var lineSize=0
        override fun read(buffer:CharArray,offset:Int,length:Int):Int{
            val read=super.read(buffer,offset,length)
            for(i in offset until offset+read){
                if(buffer[i]=='\n' || buffer[i]=='\r')lineSize=0
                else require(++lineSize<=eventLimit){"单个模型事件过大"}
            }
            return read
        }
    }.buffered()
    data class Call(var id:String="",val name:StringBuilder=StringBuilder(),val arguments:StringBuilder=StringBuilder())
    val usage=NativeUsageReader()
    val calls=sortedMapOf<Int,Call>()
    val text=StringBuilder()
    val event=StringBuilder()
    var finished=false
    var started=false
    var remaining=payloadLimit
    var truncated=false
    fun account(chunk:String,generated:Boolean=true):String {
        if(chunk.isNotEmpty())onProgress()
        remaining-=chunk.length
        require(remaining>=0){"模型正文和工具参数超过 4 Mi 字符，请分段输出"}
        if(generated)pulses?.down(chunk)
        return chunk
    }
    var done=false
    var published=0
    var lastPublish=0L
    fun consume(){
        val payload=event.toString().trim()
        event.setLength(0)
        if(payload.isEmpty())return
        if(payload=="[DONE]"){done=true;return}
        val json=JSONObject(payload)
        if(!json.isNull("error")){
            val fault=json.optJSONObject("error")
            // Some compatible servers send HTTP 200 followed by a typed rejection.
            // This is still a model request. Never retry a started generation.
            if(!started && !finished && fault!=null){
                val kind=fault.optString("code").ifBlank {fault.optString("type")}
                val status=ModelRetry.rejection(kind,fault.optInt("status",0))
                if(ModelRetry.transient(status))throw ModelRetry.Status(status,null)
                if(kind=="context_length_exceeded")throw ContextRejected()
            }
            error("模型返回流错误")
        }
        usage.read(json)?.let {pulses?.observeCache(it);onUsage(it)}
        val choices=json.optJSONArray("choices") ?: return
        val choice=(0 until choices.length()).map {choices.getJSONObject(it)}.firstOrNull {it.optInt("index",0)==0} ?: return
        val delta=choice.optJSONObject("delta")
        if(delta!=null){
            if(!started)started=delta.keys().asSequence().any {name->
                name!="role" && !delta.isNull(name) && delta.optString(name).isNotEmpty()
            }
            if(summary?.native(delta)==true){
                onProgress()
                val part=delta.opt("reasoning_summary") as? String ?: delta.opt("reasoning_content") as? String
                    ?: delta.opt("reasoning") as? String
                part?.let {pulses?.down(it)}
            }
            if(!delta.isNull("content"))text.append(account(delta.getString("content")))
            val chunks=delta.optJSONArray("tool_calls")
            if(chunks!=null)for(i in 0 until chunks.length()){
                val part=chunks.getJSONObject(i)
                val slot=if(part.isNull("index")){
                    // A missing index is unambiguous only for a single call.
                    require(chunks.length()==1 && (calls.isEmpty() || calls.keys==setOf(0))){"工具调用缺少序号"}
                    0
                }else part.getInt("index")
                require(slot in 0..127){"工具调用序号无效"}
                val call=calls.getOrPut(slot){Call()}
                if(!part.isNull("id")){
                    val id=account(part.getString("id"),generated=false)
                    require(call.id.isEmpty() || id==call.id){"同一工具序号的调用 ID 发生变化"}
                    call.id=id
                }
                part.optJSONObject("function")?.let {fn->
                    if(!fn.isNull("name"))call.name.append(account(fn.getString("name")))
                    if(!fn.isNull("arguments"))call.arguments.append(account(fn.getString("arguments")))
                }
            }
        }
        val now=System.nanoTime()
        if(planOnly)require(text.length<=skyPlanLimit){"手机操作计划过长"}
        if(text.length!=published && (planOnly || now-lastPublish>=120_000_000L)){
            onText(text.toString());published=text.length;lastPublish=now
        }
        if(!choice.isNull("finish_reason")){
            finished=true
            if(choice.optString("finish_reason")=="length")truncated=true
        }
    }
    while(!done){
        val line=reader.readLine() ?: break
        if(line.isEmpty())consume() else if(line.startsWith("data:")){
            if(event.isNotEmpty())event.append('\n')
            val start=if(line.startsWith("data: "))6 else 5
            require(event.length+line.length-start<=eventLimit){"单个模型事件过大"}
            event.append(line,start,line.length)
        }
    }
    if(event.isNotEmpty())consume()
    if(text.length!=published)onText(text.toString())
    check(!truncated){truncatedReply}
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
