package com.alky.aide

import android.content.Context
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow

internal const val flowWebhookPort=39741
internal val webhookReady=MutableStateFlow(false)

internal fun webhookSignature(key:String,id:String):String {
    val signer=Mac.getInstance("HmacSHA256")
    signer.init(SecretKeySpec(key.toByteArray(Charsets.US_ASCII),"HmacSHA256"))
    return signer.doFinal(id.toByteArray(Charsets.US_ASCII)).toHexString()
}

// Local signal only, never a request body, URL, token in a URL or arbitrary command.
// Keys stay with the sender, even if another app binds the port while AIDE is away.
internal fun parseWorkflowHook(input:InputStream,now:Long):Pair<String,String>? {
    val header=StringBuilder()
    val deadline=System.nanoTime()+1_500_000_000L
    while(header.length<4096 && !header.endsWith("\r\n\r\n")){
        if(System.nanoTime()-deadline>=0)return null
        val byte=input.read()
        if(byte!=13 && byte!=10 && byte !in 32..126)return null
        header.append(byte.toChar())
    }
    if(!header.endsWith("\r\n\r\n"))return null
    val rows=header.dropLast(4).toString().split("\r\n")
    if(rows.first()!="POST /trigger HTTP/1.1")return null
    val headers=mutableMapOf<String,String>()
    for(row in rows.drop(1)){
        val name=row.substringBefore(':').lowercase()
        if(!name.matches(Regex("[a-z0-9-]+")) || ':' !in row || name in headers)return null
        headers[name]=row.substringAfter(':').trim()
    }
    if(headers["host"]!="127.0.0.1:$flowWebhookPort" || headers["content-length"]!="0" ||
        headers.containsKey("transfer-encoding") || headers.containsKey("origin"))return null
    val event=headers["x-aide-event"] ?: return null
    if(!event.matches(Regex("[0-9]{10}:[a-zA-Z0-9_-]{8,64}")) ||
        event.substringBefore(':').toLong() !in (now-60)..(now+60))return null
    val signature=headers["x-aide-signature"] ?: return null
    if(!signature.matches(Regex("[a-f0-9]{64}")))return null
    return event to signature
}

internal class FlowLoopback(private val context:Context):AutoCloseable {
    private val closed=AtomicBoolean()
    @Volatile private var server:ServerSocket?=null
    @Volatile private var working:Socket?=null
    fun start(){
        thread(name="AIDE-workflow-hook",isDaemon=true){
            try{
                ServerSocket().use { listener->
                    server=listener
                    if(closed.get())return@use
                    listener.reuseAddress=true
                    listener.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"),flowWebhookPort),4)
                    webhookReady.value=true
                    while(!closed.get()){
                        listener.accept().use {socket->
                            working=socket
                            if(!closed.get())runCatching {handle(socket)}
                            working=null
                        }
                    }
                }
            }catch(_:java.io.IOException){
                // Port conflict is shown in the trigger panel. Never fallback to 0.0.0.0.
            }finally{
                if(!closed.get())webhookReady.value=false
            }
        }
    }
    private fun handle(socket:Socket){
        if(!socket.inetAddress.isLoopbackAddress)return
        socket.soTimeout=1200
        val data=parseWorkflowHook(socket.getInputStream().buffered(),System.currentTimeMillis()/1000)
        val ok=data!=null && !closed.get() && FlowAlarms.signal(context,"hook","webhook",data.first,credential=data.second)>0
        val result=if(ok)"202 Accepted" else "403 Forbidden"
        socket.getOutputStream().write("HTTP/1.1 $result\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
    }
    override fun close(){
        closed.set(true)
        webhookReady.value=false
        runCatching {server?.close()}
        runCatching {working?.close()}
    }
}
