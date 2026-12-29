package com.alky.aide

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only transport failures may be retried. No directory contents or grants are cached. */
internal class DeviceDisconnected(cause:Throwable?=null):
    IllegalStateException("设备服务连接中断，请检查 Shizuku 或 Sui 后重试",cause)

/** Serializes short directory reads, independently of the phone-use session and installer. */
internal class DeviceReadChannel<T:Any>(
    private val scope:CoroutineScope,
    private val alive:(T)->Boolean,
    private val disconnect:suspend (T)->Unit,
    private val idleMillis:Long=15_000,
    private val retryMillis:Long=150
) {
    private val mutex=Mutex()
    private var current:T?=null
    private var idle:Job?=null

    private suspend fun drop(){
        val old=current ?: return
        current=null
        withContext(NonCancellable){disconnect(old)}
    }

    suspend fun <R> read(authorize:()->Unit,connect:suspend ()->T,operation:(T)->R):R=mutex.withLock {
        idle?.cancel()
        suspend fun attempt():R{
            try {
                currentCoroutineContext().ensureActive()
                authorize()
                val link=current?.takeIf(alive) ?: run {
                    drop()
                    connect().also {current=it}
                }
                currentCoroutineContext().ensureActive()
                authorize()
                val result=operation(link)
                // The user can revoke access or leave the conversation during IPC.
                currentCoroutineContext().ensureActive()
                authorize()
                return result
            }catch(e:DeviceDisconnected){
                drop()
                throw e
            }catch(e:SecurityException){
                drop()
                throw e
            }
        }
        try {
            attempt()
        }catch(_:DeviceDisconnected){
            delay(retryMillis)
            attempt()
        }finally{
            current?.let {owner->
                idle=scope.launch {
                    delay(idleMillis)
                    mutex.withLock {
                        ensureActive()
                        if(current===owner)drop()
                    }
                }
            }
        }
    }
}
