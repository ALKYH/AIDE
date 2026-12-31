package com.alky.aide

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.net.ProtocolException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException

/** One retry budget per provider request, never per agent turn or tool invocation. */
internal object ModelRetry {
    const val key="modelRequestRetries"
    const val defaultRetries=5
    val choices=(0..8).map(Int::toString)
    fun count(value:String?)=value?.toIntOrNull()?.takeIf {it in 0..8} ?: defaultRetries
    @Volatile var limit:()->Int={defaultRetries}

    class Status(val code:Int,val retryAfter:String?):IllegalArgumentException("模型服务 HTTP $code")
    fun rejection(code:String, status:Int=0)=when(code){
        "rate_limit_exceeded","rate_limit_error"->429
        "server_error","temporarily_unavailable","overloaded_error"->503
        else->code.toIntOrNull() ?: status
    }
    fun transient(code:Int)=code in setOf(408,425,429,500,502,503,504)
    fun after(value:String?,now:Long=System.currentTimeMillis()):Long {
        val text=value?.trim() ?: return 0L
        text.toLongOrNull()?.let {return it.coerceIn(0,86400)*1000}
        return runCatching {
            (ZonedDateTime.parse(text,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()-now).coerceAtLeast(0)
        }.getOrDefault(0L)
    }

    suspend fun <T> request(retries:Int=limit(),wait:suspend (Long)->Unit={delay(it)},
                            attempt:suspend (Int)->T):T {
        require(retries in 0..8)
        var index=0
        while(true) {
            currentCoroutineContext().ensureActive()
            try { return attempt(index) }
            catch(e:Exception) {
                currentCoroutineContext().ensureActive()
                if(index>=retries)throw e
                val minimum=when(e){
                    is Status -> if(transient(e.code))after(e.retryAfter) else throw e
                    is IOException -> if(e is SSLException || e is ProtocolException ||
                        e is java.net.MalformedURLException || e is java.io.FileNotFoundException)throw e else 0L
                    else -> throw e
                }
                // Do not retry early if a provider requests a long cooldown.
                if(minimum>60_000)throw e
                wait(maxOf(minimum,(500L shl index).coerceAtMost(16_000L)))
                index++
            }
        }
    }
}
