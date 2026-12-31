package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resumeWithException

// Heartbeats and empty deltas cannot keep a stalled model alive.
internal suspend fun <T:Any> withModelProgress(idleMillis:Long=130_000L,block:suspend (()->Unit)->T):T=coroutineScope {
    val progress=AtomicLong(System.nanoTime())
    val work=async {block {progress.set(System.nanoTime())}}
    while(!work.isCompleted){
        val remaining=idleMillis-TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-progress.get())
        if(remaining<=0)throw java.net.SocketTimeoutException("模型请求超时，可以重试")
        withTimeoutOrNull(remaining){work.await()}?.let {return@coroutineScope it}
    }
    work.await()
}

private val modelWorkers=ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,ArrayBlockingQueue(4)).apply {
    allowCoreThreadTimeOut(true)
}

// Only pre-generation, explicit context-size rejections are recoverable by
// shrinking a Native request. Never treat a network error as this signal.
internal class ContextRejected : IllegalStateException("模型上下文已满。已保留进度，请缩短输入或切换更大窗口的模型。")
internal fun rejectedContext(reason:String):Boolean {
    val message=reason.lowercase()
    return listOf("context_length_exceeded","maximum context length","context window exceeded",
        "context window is full","prompt is too long","input exceeds the context","too many input tokens",
        "上下文长度超出","超出上下文窗口","超过最大上下文").any {it in message}
}

private fun HttpsURLConnection.readModelJson(limit:Int=2*1024*1024,pulse:TokenPulse?=null):JSONObject {
    val bytes=inputStream.use { stream ->
        val out=java.io.ByteArrayOutputStream()
        val buffer=ByteArray(8192)
        while(true){
            val count=stream.read(buffer)
            if(count<0)break
            pulse?.bytesReceived(count)
            require(out.size()+count<=limit){"模型数据超过 ${limit/1024/1024} MiB，请分段请求"}
            out.write(buffer,0,count)
        }
        out.toByteArray()
    }
    return JSONObject(bytes.toString(Charsets.UTF_8))
}

fun msg(role:String, text:String)=JSONObject().put("role",role).put("content",text)
internal fun chatEndpoint(value: String): String {
    val uri = runCatching { URI(value.trim()) }.getOrNull()
    require(uri != null && uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
        uri.rawUserInfo == null && uri.rawFragment == null) { "请输入有效的 HTTPS 服务地址" }
    val path = uri.rawPath.orEmpty().trimEnd('/')
    val fullPath = when {
        path.isEmpty() -> "/v1/chat/completions"
        path.endsWith("/v1") -> path + "/chat/completions"
        else -> path
    }
    return "https://" + uri.rawAuthority + fullPath + (uri.rawQuery?.let { "?" + it } ?: "")
}

interface TurnEngine : java.io.Closeable {
    suspend fun next(history: JSONArray, allowed: Set<String>, onText: ((String) -> Unit)? = null): JSONObject
    override fun close() {}
}

internal fun rejectedFunctionSchema(error:String):Boolean {
    val reason=error.lowercase()
    return "invalid_function_parameters" in reason ||
        ("tool" in reason || "function" in reason) &&
        ("invalid schema" in reason || "additionalproperties" in reason || "required must" in reason)
}

class Agent(val endpoint:String,val model:String,val token:String,private val phoneLowEffort:Boolean=false,
    private val connect:(URL)->HttpsURLConnection={it.openConnection() as HttpsURLConnection}) : TurnEngine {
    internal var reasoningEffort:String?=null
    internal var summary:TurnSummary?=null
    internal var pulses:TokenPulse?=null
    internal var recorder:RequestRecorder?=null
    internal var reportUsage:((ContextUsage)->Unit)?=null
    internal var lastUsage:ContextUsage?=null
        private set
    internal val windows=JSONObject()
    private var requestUsage=true
    private var strictTools=false
    private fun open(address: String): HttpsURLConnection =
        connect(URL(address)).apply {
            instanceFollowRedirects=false
            connectTimeout=20000
            readTimeout=120000
            setRequestProperty("Accept","application/json")
            if(token.isNotBlank()) setRequestProperty("Authorization","Bearer "+token)
        }

    fun listModels(onCapabilities: (JSONObject)->Unit = {}): List<String> {
        val uri = URI(chatEndpoint(endpoint))
        require(uri.rawPath.endsWith("/chat/completions")) { "此自定义地址请手动填写模型 ID" }
        val address = uri.resolve("../models").toString() + (uri.rawQuery?.let { "?" + it } ?: "")
        val conn = open(address)
        try {
            require(conn.responseCode in 200..299) { "模型列表 HTTP "+conn.responseCode+"，可手动填写模型 ID" }
            val models = conn.readModelJson().getJSONArray("data")
            val caps=JSONObject()
            for(i in 0 until models.length()){
                val entry=models.optJSONObject(i) ?: continue
                val id=entry.optString("id")
                if(id.isNotBlank())entry.windowTokens()?.let {windows.put(id,it)}
                val levels=entry.optJSONArray("supported_reasoning_efforts") ?: entry.optJSONArray("supportedReasoningEfforts") ?: continue
                if(id.isNotBlank())caps.put(id,JSONArray(levels.effortNames()))
            }
            onCapabilities(caps)
            return (0 until models.length()).mapNotNull { models.optJSONObject(it)?.optString("id") }
                .filter { it.isNotBlank() }.distinct().sorted()
        } finally { conn.disconnect() }
    }

    override suspend fun next(history:JSONArray, allowed:Set<String>, onText:((String)->Unit)?) =
        ModelRetry.request { nextAttempt(history,allowed,onText) }

    private suspend fun nextAttempt(history:JSONArray, allowed:Set<String>, onText:((String)->Unit)?):JSONObject {
        val accepted=java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            return withModelProgress {progress->
                suspendCancellableCoroutine { wait ->
                    val connection=AtomicReference<HttpsURLConnection?>()
                    val task=Runnable {
                        if(wait.isActive)wait.resumeWith(runCatching { request(history,allowed,onText,{
                            if(!wait.isActive)throw kotlinx.coroutines.CancellationException()
                            progress()
                        },accepted={accepted.set(true)}) { conn ->
                            connection.set(conn)
                            if(!wait.isActive)throw kotlinx.coroutines.CancellationException()
                        } })
                    }
                    wait.invokeOnCancellation {
                        modelWorkers.remove(task)
                        connection.get()?.let { conn -> Thread({conn.disconnect()},"aide-model-close").apply {isDaemon=true;start()} }
                    }
                    try {modelWorkers.execute(task)} catch(e:java.util.concurrent.RejectedExecutionException){
                        wait.resumeWithException(IllegalStateException("模型请求繁忙，请稍后重试",e))
                    }
                }
            }
        } catch(e:java.io.IOException) {
            if(accepted.get())throw IllegalStateException("模型回复中断，未重复发送请求",e)
            throw e
        }
    }

    fun step(history:JSONArray,allowed:Set<String>, opened:(HttpsURLConnection)->Unit={}):JSONObject =
        request(history,allowed,null,opened=opened)

    private fun request(history:JSONArray,allowed:Set<String>,onText:((String)->Unit)?,progress:()->Unit={},forceJson:Boolean=false,accepted:()->Unit={},opened:(HttpsURLConnection)->Unit):JSONObject {
        val conn=open(chatEndpoint(endpoint))
        var measured:ContextUsage?=null
        var receipt:((ContextUsage)->Unit)?=null
        try {
            opened(conn)
            conn.requestMethod="POST"; conn.doOutput=true
            conn.setRequestProperty("Content-Type","application/json")
            val payload=if(allowed.any {name->SkyTool.entries.any {it.wire==name}}){
                skyChatRequest(model,history,allowed,phoneLowEffort)
            } else {
                val strict=if(strictTools)allowed as? ProjectedTools else null
                val enabled=strict?.strictDefinitions() ?: agentToolDefinitions(allowed)
                val messages=if(strict==null)history else JSONArray().apply {
                    put(msg("system","Compatibility mode. Use only the individual names and parameters in the current tool list. Grouped actions in earlier instructions are shorthand."))
                    for(i in 0 until history.length())put(history.get(i))
                }
                JSONObject().put("model",model).put("messages",messages).also {
                    if(enabled.length()>0)it.put("tools",enabled)
                    reasoningEffort?.takeIf(String::isNotBlank)?.let {level->it.put("reasoning_effort",level)}
                }
            }
            if(onText!=null && !forceJson){
                payload.put("stream",true)
                if(requestUsage)payload.put("stream_options",JSONObject().put("include_usage",true))
                conn.setRequestProperty("Accept","text/event-stream, application/json")
            }
            val bytes=payload.toString().toByteArray()
            conn.outputStream.use { it.write(bytes) }
            receipt=recorder?.sent(bytes,token)
            pulses?.bytesSent(bytes.size)
            pulses?.request(payload.optJSONArray("messages") ?: history)
            val canFallback=!strictTools && allowed is ProjectedTools && !allowed.codex && allowed.isNotEmpty()
            if(conn.responseCode in listOf(400,413,422)){
                val reason=conn.errorStream?.countReply {pulses}?.bufferedReader()?.use {reader->
                    val buffer=CharArray(1024)
                    val n=reader.read(buffer)
                    if(n>0)String(buffer,0,n) else ""
                }.orEmpty()
                if(rejectedContext(reason))throw ContextRejected()
                if(reasoningEffort!=null && reason.contains("reasoning_effort",true))
                    error("服务未接受所选推理强度，请在模型设置里切换为默认或其他支持的档位")
                if(onText!=null && !forceJson && requestUsage && (reason.contains("stream_options",true) || reason.contains("include_usage",true))){
                    requestUsage=false
                    return request(history,allowed,onText,progress,accepted=accepted,opened=opened)
                }
                // An explicit schema rejection precedes generation. Never
                // retry a timeout, partial response, or an actual tool call.
                if(canFallback && rejectedFunctionSchema(reason)){
                    strictTools=true
                    return request(history,allowed,onText,progress,forceJson,accepted,opened)
                }
                if(onText!=null && !forceJson && "stream" in reason.lowercase())return request(history,allowed,onText,progress,true,accepted,opened)
            }
            if(conn.responseCode !in 200..299)throw ModelRetry.Status(conn.responseCode,conn.getHeaderField("Retry-After"))
            accepted()
            val answer=if(onText!=null && conn.contentType.orEmpty().startsWith("text/event-stream",ignoreCase=true)){
                conn.inputStream.countReply {pulses}.reader(Charsets.UTF_8).use {readChatEvents(it,onText,{value->measured=value},progress,history.optJSONObject(0)?.optBoolean("aidePlanOnly")==true,summary,pulses)}
            }else{
                val response=conn.readModelJson(8*1024*1024,pulses)
                progress()
                measured=nativeUsage(response)
                val choice=response.getJSONArray("choices").getJSONObject(0)
                val message=choice.getJSONObject("message")
                pulses?.reply(message)
                summary?.native(message)
                if(choice.optString("finish_reason")=="length"){
                    if(!message.isNull("content"))onText?.invoke(message.optString("content"))
                    error(truncatedReply)
                }
                message
            }
            lastUsage=measured ?: estimateNativeUsage(payload,answer)
            measured=lastUsage
            return answer
        } finally {
            conn.disconnect()
            // Even a truncated completion may have supplied a final usage event.
            measured?.let {receipt?.invoke(it);reportUsage?.invoke(it)}
        }
    }
}

/** Estimate only text, tool schemas and message framing. Binary payload size is not vision cost. */
internal fun estimateNativeUsage(payload:JSONObject,answer:JSONObject):ContextUsage {
    val messages=payload.optJSONArray("messages")
    var units=payload.optJSONArray("tools")?.let {textUnits(it.toString())} ?: 0L
    if(messages!=null)for(i in 0 until messages.length()){
        val message=messages.optJSONObject(i) ?: continue
        units+=messageUnits(message)+12L
    }
    val parts=TokenParts(input=(units+3)/4,output=(messageUnits(answer)+3)/4)
    return ContextUsage(parts.total,estimated=true,parts=parts)
}
