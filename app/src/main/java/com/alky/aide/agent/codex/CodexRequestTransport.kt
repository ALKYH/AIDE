package com.alky.aide

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.buffer
import okio.source
import org.json.JSONObject
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Rust builds the final Responses input after thread resume and each tool step.
 * Give this one engine instance a short-lived loopback capability instead of the
 * service key. Only the configured HTTPS provider and Responses routes are valid.
 */
internal class CodexRequestTransport(
    private val base:String, private val key:String, private val capture:RequestRecorder?
):Closeable {
    private val listener=ServerSocket(0,4,InetAddress.getByName("127.0.0.1"))
    val url="http://127.0.0.1:"+listener.localPort
    val capability=UUID.randomUUID().toString()+UUID.randomUUID()
    @Volatile private var active:Socket?=null
    @Volatile private var call:Call?=null
    private val lifetime=kotlinx.coroutines.SupervisorJob()
    private val client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(20,TimeUnit.SECONDS)
        .readTimeout(120,TimeUnit.SECONDS).build()

    init {
        thread(name="AIDE Responses",isDaemon=true) {
            while(!listener.isClosed){
                val peer=try { listener.accept() } catch(_:Exception){ break }
                active=peer
                peer.use {
                    if(!listener.isClosed)runCatching { exchange(peer) }
                }
                active=null
                call=null
            }
        }
    }
    override fun close(){
        runCatching { listener.close() }
        lifetime.cancel()
        call?.cancel()
        runCatching { active?.close() }
        client.connectionPool.evictAll()
    }
    private fun exchange(peer:Socket) {
        peer.soTimeout=5000
        val source=peer.source().buffer()
        val route=when(source.readUtf8LineStrict(512)) {
            "POST /responses HTTP/1.1" -> "/responses"
            "POST /responses/compact HTTP/1.1" -> "/responses/compact"
            else -> return
        }
        val headers=mutableMapOf<String,String>()
        var budget=65536L
        while(budget>0) {
            val line=source.readUtf8LineStrict(budget)
            if(line.isEmpty())break
            budget-=line.length+2
            val name=line.substringBefore(':').lowercase()
            require(name !in headers)
            headers[name]=line.substringAfter(':').trim()
        }
        require(budget>0 && headers["authorization"]=="Bearer "+capability)
        require("transfer-encoding" !in headers && "content-encoding" !in headers)
        val size=requireNotNull(headers["content-length"]?.toLongOrNull())
        require(size in 1..64L*1024*1024)
        val bytes=source.readByteArray(size)
        val request=Request.Builder().url(base+route).post(bytes.toRequestBody("application/json".toMediaType()))
        for((name,value) in headers) {
            if(name.startsWith("x-") || name in setOf("accept","user-agent","openai-beta","originator",
                "session_id","conversation_id","thread_id","traceparent","tracestate","openai-organization","openai-project"))
                request.header(name,value)
        }
        if(key.isNotBlank())request.header("Authorization","Bearer "+key)
        var measured:((ContextUsage)->Unit)?=null
        val http=client.newBuilder().eventListener(object:EventListener(){
            override fun requestBodyEnd(call:Call,byteCount:Long) {
                if(byteCount==size)measured=capture?.sent(bytes,key)
            }
        }).build()
        val payload=request.build()
        val out=peer.getOutputStream()
        // Retry only the current upstream request. Never restart a Rust turn,
        // replay a dynamic tool or reconnect a stream that reached the client.
        val retries=ModelRetry.limit()
        val reply=kotlinx.coroutines.runBlocking(lifetime) {
            ModelRetry.request(retries) { index->
                val upstream=http.newCall(payload)
                call=upstream
                if(listener.isClosed)throw kotlinx.coroutines.CancellationException()
                val response=upstream.execute()
                val retryAfter=response.header("Retry-After")
                if(index<retries && ModelRetry.after(retryAfter)<=60_000){
                    val status=if(response.code==200 && route=="/responses" &&
                        response.header("Content-Type").orEmpty().substringBefore(';').trim().equals("text/event-stream",true))
                        response.body?.source()?.let(::firstResponsesRejection) ?: response.code
                    else response.code
                    if(ModelRetry.transient(status)){
                        response.close()
                        throw ModelRetry.Status(status,retryAfter)
                    }
                }
                response
            }
        }
        reply.use { response->
            val head=buildString {
                append("HTTP/1.1 ").append(response.code).append(" Response\r\nConnection: close\r\n")
                for((name,value) in response.headers) {
                    if(name.startsWith("x-",true) || name.lowercase() in setOf(
                            "content-type","retry-after","openai-model","openai-processing-ms"))
                        append(name).append(": ").append(value).append("\r\n")
                }
                append("\r\n")
            }
            out.write(head.toByteArray())
            val stream=response.body?.byteStream() ?: return
            val meter=ResponseUsageReader { measured?.invoke(it) }
            val buffer=ByteArray(16384)
            while(true){
                val n=stream.read(buffer)
                if(n<0)break
                if(measured!=null)meter.feed(buffer,n)
                out.write(buffer,0,n)
            }
            meter.finish()
        }
    }
}

/** Look only at the first SSE event without consuming any bytes. Once a
 * response has started, including response.created, Codex owns the stream.
 * A truncated, unrecognized or oversized event can never trigger a retry. */
internal fun firstResponsesRejection(source:okio.BufferedSource):Int? {
    try {
        val peek=source.peek()
        var remaining=16384L
        var name=""
        var payload:String?=null
        while(remaining>0){
            val size=peek.indexOf(10.toByte(),0,remaining)
            if(size<0)return null
            val line=peek.readUtf8LineStrict(size)
            remaining-=size+1
            when {
                line.isEmpty()->break
                line.startsWith(":")->continue
                line.startsWith("event:") && name.isEmpty()->{
                    name=line.substringAfter(':').trim()
                    if(name!="error" && name!="response.failed")return null
                }
                line.startsWith("data:") && payload==null->payload=line.substringAfter(':').trim()
                else->return null
            }
        }
        if(remaining<=0 || payload.isNullOrBlank())return null
        val event=JSONObject(payload)
        val type=event.optString("type",name)
        if(name.isNotEmpty() && name!=type)return null
        if(event.has("delta") || event.has("output") || event.has("item"))return null
        val fault=when(type){
            "response.failed"->{
                val failed=event.optJSONObject("response") ?: return null
                if(failed.optString("status")!="failed" || (failed.optJSONArray("output")?.length() ?: 0)!=0 ||
                    !failed.isNull("usage"))return null
                failed.optJSONObject("error") ?: return null
            }
            "error"->event.optJSONObject("error") ?: event
            ""->event.optJSONObject("error") ?: return null
            else->return null
        }
        val code=fault.optString("code").ifBlank {fault.optString("type")}
        return ModelRetry.rejection(code,fault.optInt("status",0)).takeIf(ModelRetry::transient)
    }catch(_:Exception){return null}
}

/** Only consume usage from this HTTP response, never the cumulative thread counter. */
internal class ResponseUsageReader(private val report:(ContextUsage)->Unit) {
    private val line=java.io.ByteArrayOutputStream()
    private var skip=false
    fun feed(bytes:ByteArray,n:Int) {
        var start=0
        for(i in 0 until n)if(bytes[i]==10.toByte()){
            append(bytes,start,i-start)
            finish()
            start=i+1
        }
        append(bytes,start,n-start)
    }
    private fun append(data:ByteArray,start:Int,size:Int) {
        if(line.size()+size>4*1024*1024)skip=true
        if(!skip)line.write(data,start,size)
    }
    fun finish(){
        if(!skip && line.size()>0)runCatching {
            val text=line.toString("UTF-8")
            if("\"usage\"" in text) {
                val event=JSONObject(text.removePrefix("data:").trim())
                nativeUsage(event.optJSONObject("response") ?: event)?.let(report)
            }
        }
        line.reset()
        skip=false
    }
}
