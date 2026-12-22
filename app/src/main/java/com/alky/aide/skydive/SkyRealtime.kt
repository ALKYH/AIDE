package com.alky.aide

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withTimeout
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal fun skyRealtimeUrl(address:String,model:String):HttpUrl {
    val url=chatEndpoint(address).toHttpUrl()
    require(url.query==null && model.matches(Regex("[A-Za-z0-9_.:-]{1,128}"))){"请使用无查询参数的服务地址和有效实时模型 ID"}
    val path=url.encodedPath.removeSuffix("/chat/completions").removeSuffix("/responses").removeSuffix("/realtime")
    return url.newBuilder().encodedPath("$path/realtime").addQueryParameter("model",model).build()
}

// Reuse the phone-only schema and validation. Out-of-band responses keep expired
// screenshots out of the server conversation. Only the current frame travels on the wire.
internal fun skyRealtimeRequest(history:JSONArray,allowed:Set<String>):JSONObject {
    val chat=skyChatRequest("",history,allowed)
    val actions=chat.getJSONArray("tools")
    val tools=JSONArray()
    for(i in 0 until actions.length())tools.put(actions.getJSONObject(i).getJSONObject("function").put("type","function"))
    val input=JSONArray()
    val response=JSONObject().put("conversation","none").put("output_modalities",JSONArray().put("text"))
        .put("tools",tools).put("input",input)
    val messages=chat.getJSONArray("messages")
    for(i in 0 until messages.length()){
        val m=messages.getJSONObject(i)
        when(m.getString("role")){
            "system"->response.put("instructions",m.getString("content"))
            "user"->{
                val parts=m.optJSONArray("content")
                val content=JSONArray()
                if(parts==null)content.put(JSONObject().put("type","input_text").put("text",m.getString("content")))
                else for(j in 0 until parts.length()){
                    val item=parts.getJSONObject(j)
                    content.put(if(item.getString("type")=="text")
                        JSONObject().put("type","input_text").put("text",item.getString("text"))
                    else JSONObject().put("type","input_image").put("image_url",item.getJSONObject("image_url").getString("url")))
                }
                input.put(JSONObject().put("type","message").put("role","user").put("content",content))
            }
            "assistant"->{
                val call=m.getJSONArray("tool_calls").getJSONObject(0)
                input.put(call.getJSONObject("function").put("type","function_call").put("call_id",call.getString("id")))
            }
            "tool"->input.put(JSONObject().put("type","function_call_output")
                .put("call_id",m.getString("tool_call_id")).put("output",m.getString("content")))
        }
    }
    return JSONObject().put("type","response.create").put("response",response)
}

internal fun skyRealtimeFailure(error:JSONObject?):Exception {
    val code=listOf("type","code","reason").joinToString(" "){error?.optString(it).orEmpty()}.lowercase()
    return when {
        code.contains("invalid_api_key") || code.contains("authentication") -> IllegalStateException("HTTP 401")
        listOf("permission","policy","filter","forbidden","safety").any(code::contains) -> IllegalStateException("HTTP 403")
        else->SkyRealtimeUnavailable()
    }
}

internal fun skyRealtimeAnswer(response:JSONObject):JSONObject {
    val status=response.getString("status")
    if(status!="completed"){
        val detail=response.optJSONObject("status_details")
        check(status!="cancelled" && detail?.optString("type")!="cancelled"){"实时回复已停止"}
        throw skyRealtimeFailure(detail?.optJSONObject("error") ?: detail)
    }
    val output=response.getJSONArray("output")
    val calls=JSONArray()
    val text=StringBuilder()
    for(i in 0 until output.length()){
        val item=output.getJSONObject(i)
        when(item.getString("type")){
            "function_call"->calls.put(JSONObject().put("type","function").put("id",item.getString("call_id"))
                .put("function",JSONObject().put("name",item.getString("name")).put("arguments",item.getString("arguments"))))
            "message"->{
                val parts=item.getJSONArray("content")
                for(j in 0 until parts.length())text.append(parts.getJSONObject(j).getString("text"))
            }
            else->error("实时模型返回未知操作")
        }
    }
    if(text.isBlank() && calls.length()==0)throw SkyRealtimeUnavailable()
    return msg("assistant",text.toString()).apply {if(calls.length()>0)put("tool_calls",calls)}
}

private val realtimeTransport by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).pingInterval(15,TimeUnit.SECONDS).build()
}

internal class SkyRealtime(address:String,model:String,key:String,client:OkHttpClient=realtimeTransport):TurnEngine {
    private val events=Channel<JSONObject>(128)
    private val socket=client.newWebSocket(Request.Builder().url(skyRealtimeUrl(address,model)).apply {
        if(key.isNotBlank())header("Authorization","Bearer $key")
    }.build(),object:WebSocketListener(){
        override fun onMessage(webSocket:WebSocket,text:String){
            try {
                require(text.length<=512*1024)
                val event=JSONObject(text)
                when(event.getString("type")){
                    "error"->events.close(skyRealtimeFailure(event.optJSONObject("error")))
                    "response.output_text.delta","response.done"->check(events.trySend(event).isSuccess)
                }
            }catch(_:Exception){events.close(IOException());webSocket.cancel()}
        }
        override fun onClosing(webSocket:WebSocket,code:Int,reason:String){events.close(IOException())}
        override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?){
            events.close(when {
                response==null->IOException(t)
                response.isSuccessful->SkyRealtimeUnavailable() // Gateway returned ordinary HTTP.
                else->IllegalStateException("HTTP "+response.code)
            })
        }
    })
    private var waiting=false
    override suspend fun next(history:JSONArray,allowed:Set<String>,onText:((String)->Unit)?):JSONObject=withTimeout(45000){
        check(!waiting)
        // A failed upgrade can precede the first observation. Preserve the
        // handshake status (especially auth failures) even if send returns false.
        if(!socket.send(skyRealtimeRequest(history,allowed).toString())){
            events.tryReceive().exceptionOrNull()?.let {throw it}
            throw SkyRealtimeUnavailable()
        }
        waiting=true
        val partial=StringBuilder()
        var result:JSONObject?=null
        while(result==null){
            val event=if(partial.isEmpty()){
                withTimeoutOrNull(12000){events.receive()} ?: throw SkyRealtimeUnavailable()
            }else events.receive()
            when(event.getString("type")){
                "response.output_text.delta"->{
                    partial.append(event.getString("delta"))
                    require(partial.length<=64000)
                    onText?.invoke(partial.toString())
                }
                "response.done"->result=try {skyRealtimeAnswer(event.getJSONObject("response"))}
                    catch(_:org.json.JSONException){throw SkyRealtimeUnavailable()}
            }
        }
        waiting=false
        result
    }
    override fun close(){
        events.cancel()
        // A cancelled inference can never be mistaken for a subsequent command.
        if(waiting)socket.cancel() else socket.close(1000,null)
    }
}
