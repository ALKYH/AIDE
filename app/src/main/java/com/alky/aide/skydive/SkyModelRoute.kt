package com.alky.aide

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import javax.net.ssl.SSLException

internal class SkyDowngrade(val reason:String):Exception(reason)
internal class SkyRealtimeUnavailable:Exception("实时模型暂不可用")

// One-way for this foreground session. Never change the provider, key,
// execution permissions, or persisted preferences because of a transport error.
internal class SkyModelRoute(private val preferLive:Boolean,private val direct:Boolean){
    var live=preferLive
        private set
    var controlsOnly=direct
        private set
    val notice get()=when {
        controlsOnly && !direct->"已改用控件文字"
        !live && preferLive->"已切换至对话模型"
        else->""
    }

    fun downgrade(error:Exception,hasImage:Boolean):Boolean {
        if(error is CancellationException && error !is TimeoutCancellationException)return false
        if(generateSequence<Throwable>(error){it.cause}.take(6).any {it is SSLException})return false
        val code=Regex("""(?:^| )HTTP (\d{3})$""").find(error.message.orEmpty())?.groupValues?.get(1)?.toInt()
        if(code==401 || code==403)return false
        when {
            live && (error is SkyRealtimeUnavailable || error is IOException || error is TimeoutCancellationException ||
                code in setOf(400,404,405,408,413,415,422,426,429,500,501,502,503,504))->live=false
            !live && !controlsOnly && hasImage && code in setOf(400,413,415,422)->controlsOnly=true
            else->return false
        }
        return true
    }

    // Wrap only the model call. Never turn an action, approval, or foreground
    // failure into a model retry. The caller must re-observe on a fresh ticket.
    suspend fun <T> request(hasImage:Boolean,block:suspend ()->T):T {
        try {return block()}
        catch(e:Exception){
            currentCoroutineContext().ensureActive()
            if(downgrade(e,hasImage))throw SkyDowngrade(notice)
            throw e
        }
    }
}
