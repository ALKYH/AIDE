package com.alky.aide

import android.util.Base64
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Android client for the existing AIDE /v1 bridge. Host and PTY credentials are
 * ephemeral. Neither the terminal nor this HTTP client is exposed to model tools. */
internal data class BridgeProject(val id:String,val name:String,val tasks:List<String>,val terminal:Boolean)

internal fun bridgeAddress(raw:String):HttpUrl {
    val base=raw.trim().toHttpUrlOrNull()
    require(base!=null && base.isHttps && base.username.isEmpty() && base.password.isEmpty() &&
        base.query==null && base.fragment==null && base.encodedPath in setOf("/","/v1","/v1/")){
        "请填写 HTTPS 服务器地址，不要包含凭据、参数或其他路径"
    }
    return base.newBuilder().encodedPath("/v1/").build()
}

internal class BridgeRuntime(address:String,private val token:String,client:OkHttpClient=transport) {
    private val base=bridgeAddress(address)
    // Never redirect credentials or replay a POST after a transport failure.
    private val http=client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(16,TimeUnit.SECONDS).build()
    init {require(token.validBridgeKey(24)){"请填写有效的工作区令牌"}}

    private suspend fun post(operation:String,data:JSONObject=JSONObject()):JSONObject =
        suspendCancellableCoroutine {continuation->
            val request=Request.Builder().url(base.newBuilder().addPathSegment(operation).build())
                .header("Authorization","Bearer $token")
                .post(data.toString().toRequestBody("application/json".toMediaType())).build()
            val call=http.newCall(request)
            continuation.invokeOnCancellation {call.cancel()}
            call.enqueue(object:Callback{
                override fun onFailure(call:Call,e:IOException){
                    continuation.resumeWithException(IOException("远程连接已断开，请确认主机与网络状态"))
                }
                override fun onResponse(call:Call,response:Response){
                    val result=try{
                        response.use {
                            if(!it.isSuccessful)throw IOException(when(it.code){
                                401,403 ->"授权失败，请检查令牌"
                                in 300..399 ->"已拒绝重定向，请填写最终服务地址"
                                else ->"远程请求未完成 · HTTP "+it.code
                            })
                            val source=it.body?.source() ?: throw IOException("远端返回空响应")
                            if(source.request(1_048_577L))throw IOException("远端响应过大")
                            JSONObject(source.readUtf8())
                        }
                    }catch(e:Exception){
                        continuation.resumeWithException(if(e is IOException)e else IOException("不兼容的远程工作区响应"))
                        return
                    }
                    continuation.resume(result)
                }
            })
        }

    suspend fun connect():BridgeProject{
        val json=post("info")
        val names=json.getJSONArray("tasks")
        require(names.length()<=128){"任务清单过长"}
        val tasks=List(names.length()){names.getString(it).displayName()}.distinct()
        return BridgeProject(json.getString("project").displayName(),json.getString("name").displayName(),tasks,
            json.optBoolean("terminal"))
    }

    /** Poll state using a client-generated request ID. Never issue a second task POST. */
    suspend fun runTask(project:BridgeProject,name:String,output:(String)->Unit){
        require(name in project.tasks){"此任务未在主机配置中启用"}
        check(connect()==project){"远端项目已切换，请重新连接"}
        val job=UUID.randomUUID().toString()
        val ref=JSONObject().put("id",job)
        var terminal=false
        try{
            var state=post("task",JSONObject().put("id",job).put("task",name))
            while(true){
                output(state.optString("text").takeLast(16384))
                when(state.getString("state")){
                    "done"->{terminal=true;return}
                    "failed","stopped"->{terminal=true;error("远程任务已停止或执行失败，请检查输出")}
                    "running"->{delay(550);state=post("poll",ref)}
                    else->error("未知任务状态")
                }
            }
        }finally{
            if(!terminal)closeSession("cancel",ref)
        }
    }

    private suspend fun closeSession(op:String,ref:JSONObject){
        withContext(NonCancellable){withTimeoutOrNull(3000){runCatching {post(op,ref)}}}
    }

    suspend fun terminal(project:BridgeProject,shellKey:String,inputs:ReceiveChannel<String>,
                         connected:()->Unit,output:(String)->Unit){
        require(shellKey.validBridgeKey(32) && shellKey!=token){"请使用与工作区令牌不同的终端令牌"}
        check(project.terminal && connect()==project){"主机未启用终端或项目已切换"}
        val result=post("terminalOpen",JSONObject().put("key",shellKey).put("rows",24).put("cols",80))
        val id=result.getString("id")
        require(id.length in 16..128)
        val ref=JSONObject().put("id",id)
        try{
            connected()
            coroutineScope {
                // Keep a single writer so actions remain ordered while terminalRead is long-polling.
                val writer=launch {
                    for(text in inputs){
                        val bytes=text.toByteArray()
                        require(bytes.size in 1..16384){"终端输入过长"}
                        post("terminalWrite",JSONObject().put("id",id).put("bytes",Base64.encodeToString(bytes,Base64.NO_WRAP)))
                    }
                }
                try{
                    val stream=TerminalText()
                    while(isActive){
                        val event=post("terminalRead",ref)
                        if(event.optBoolean("end"))break
                        val encoded=event.optString("bytes")
                        if(encoded.isNotEmpty())output(stream.append(Base64.decode(encoded,Base64.DEFAULT)))
                        else delay(120)
                    }
                }finally{writer.cancelAndJoin()}
            }
        }finally{closeSession("terminalClose",ref)}
    }

    private fun String.validBridgeKey(min:Int)=length in min..2048 && all {it.code in 33..126}
    private fun String.displayName():String{
        require(isNotBlank() && length<=160 && none {it.isISOControl()}){"远程配置名称无效"}
        return this
    }
    companion object {
        private val transport by lazy {OkHttpClient.Builder()
            .readTimeout(12,TimeUnit.SECONDS).connectTimeout(8,TimeUnit.SECONDS).build()}
    }
}

/** The bridge emits PTY chunks. Keep partial UTF-8 characters for the next read.
 * This is a bounded line console, not a full-screen terminal emulator. */
internal class TerminalText {
    private val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
    private val tail=ByteBuffer.allocate(32768+4)
    private val log=StringBuilder()
    private val ansi=Regex("""\u001b(?:\[[0-?]*[ -/]*[@-~]|\][^\u0007\u001b]*(?:\u0007|\u001b\\))""")
    fun append(bytes:ByteArray):String{
        require(bytes.size<=32768)
        tail.put(bytes)
        tail.flip()
        val decoded=CharBuffer.allocate(tail.remaining())
        decoder.decode(tail,decoded,false)
        tail.compact()
        decoded.flip()
        log.append(decoded)
        if(log.length>16384)log.delete(0,log.length-16384)
        return log.toString().replace(ansi,"").replace("\r","").filter {it=='\n' || it=='\t' || !it.isISOControl()}
    }
}
