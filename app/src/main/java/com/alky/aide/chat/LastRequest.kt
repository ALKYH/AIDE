package com.alky.aide

import android.content.Context
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal const val recordContextKey="context.recordLast"
internal fun requestSlot(project:String,thread:String) = chatDigest(project+"\u0000"+thread)

internal data class SentRequest(val id:String,val time:Long,val engine:ModelEngine,
    val bytes:ByteArray,val usage:ContextUsage?)

internal fun usageJson(value:ContextUsage) = JSONObject().apply {
    put("used",value.used)
    put("estimated",value.estimated)
    put("capacity",value.capacity)
    put("cacheReported",value.cacheReported)
    value.parts?.let {
        put("input",it.input); put("cached",it.cached); put("output",it.output)
        put("reasoning",it.reasoning); put("other",it.other)
    }
}

internal fun recordedUsage(data:JSONObject):ContextUsage {
    val parts=if(!data.has("input")) null else TokenParts(data.getLong("input"),data.getLong("cached"),
        data.getLong("output"),data.getLong("reasoning"),data.getLong("other"))
    return ContextUsage(data.getLong("used"),data.optLong("capacity").takeIf { it>0 },
        data.getBoolean("estimated"),parts,cacheReported=data.getBoolean("cacheReported"))
}

/** Payloads never enter preferences, saved UI state, logs, or the project folder. The recorder
 * owns immutable request bytes. Serialize disk work, including clears, off the network/UI threads. */
internal object LastRequests {
    private val io=Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val jobs=CoroutineScope(SupervisorJob()+io)
    val revision=MutableStateFlow(0L)
    private val failures=mutableSetOf<String>()
    private const val maxBytes=32*1024*1024
    private const val cacheBudget=80L*1024*1024
    private fun directory(ctx:Context)=File(ctx.cacheDir,"context-requests")
    fun enabled(ctx:Context)=ctx.getSharedPreferences("studio",0).getString(recordContextKey,"开")=="开"
    private fun file(ctx:Context,slot:String):File {
        require(slot.matches(Regex("[a-f0-9]{64}")))
        return File(directory(ctx),slot)
    }
    private fun cipher(slot:String,iv:ByteArray?=null):Cipher {
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        val key=appSecretKey("aide-context-cache-v1")
        if(iv==null)c.init(Cipher.ENCRYPT_MODE,key) else c.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,iv))
        c.updateAAD(slot.toByteArray())
        return c
    }
    private fun File.stats()=File(parentFile,name+".stats")
    private fun File.erase(){ delete(); stats().delete() }
    private fun mutate(block:()->Unit) {
        jobs.launch {
            runCatching(block)
            revision.value++
        }
    }
    fun clear(context:Context,slot:String?=null) {
        val ctx=context.applicationContext
        mutate {
            if(slot==null){
                directory(ctx).listFiles()?.forEach { it.delete() }
                failures.clear()
                lastId.clear()
            }else{
                file(ctx,slot).erase()
                lastId.remove(slot)
                failures.remove(slot)
            }
        }
    }
    fun sent(ctx:Context,slot:String,engine:ModelEngine,bytes:ByteArray,credential:String):String? {
        if(!enabled(ctx))return null
        val id=UUID.randomUUID().toString()
        val time=System.currentTimeMillis()
        mutate {
            if(!enabled(ctx))return@mutate
            val target=file(ctx,slot)
            val dir=target.parentFile!!
            val tmp=File(dir,"stage")
            target.erase()
            failures.remove(slot)
            try {
                require(bytes.size<=maxBytes)
                dir.mkdirs()
                // Do not cache even an accidental literal copy of the model credential.
                if(credential.isNotEmpty())require(!bytes.containsCredential(credential))
                val header=JSONObject().put("id",id).put("time",time).put("engine",engine.name)
                val cipher=cipher(slot)
                tmp.outputStream().buffered().use { out->
                    out.write(cipher.iv)
                    cipher.update((header.toString()+"\n").toByteArray())?.let(out::write)
                    out.write(cipher.doFinal(bytes))
                }
                check(tmp.renameTo(target))
                lastId[slot]=id
                var size=0L
                dir.listFiles()?.filter { it.name.length==64 }?.sortedByDescending { it.lastModified() }?.forEach {
                    size+=it.length()
                    if(size>cacheBudget && it!=target){ it.erase();lastId.remove(it.name) }
                }
            }catch(_:Exception){
                failures.add(slot)
                tmp.delete()
            }
        }
        return id
    }
    // A delayed response must never apply to a retry, the next tool step, or a cleared entry.
    fun measured(ctx:Context,slot:String,id:String,value:ContextUsage) {
        mutate {
            val target=file(ctx,slot)
            if(!target.isFile || !enabled(ctx))return@mutate
            val previous=target.stats()
            val order=lastId[slot]
            if(order==id)previous.writeText(usageJson(value).put("id",id).toString())
        }
    }
    private val lastId=mutableMapOf<String,String>()
    suspend fun load(context:Context,slot:String):SentRequest?=withContext(io) {
        if(!enabled(context))return@withContext null
        check(slot !in failures)
        val source=file(context,slot)
        if(!source.isFile)return@withContext null
        require(source.length()<=maxBytes+1024)
        val raw=source.readBytes()
        val data=cipher(slot,raw.copyOfRange(0,12)).doFinal(raw,12,raw.size-12)
        val split=data.indexOf(10.toByte())
        val meta=JSONObject(String(data,0,split,Charsets.UTF_8))
        val id=meta.getString("id")
        val usage=runCatching {
            JSONObject(source.stats().readText()).takeIf { it.optString("id")==id }?.let(::recordedUsage)
        }.getOrNull()
        SentRequest(id,meta.getLong("time"),ModelEngine.valueOf(meta.getString("engine")),
            data.copyOfRange(split+1,data.size),usage)
    }
}

private fun ByteArray.containsCredential(key:String):Boolean {
    val needle=key.toByteArray()
    if(needle.isEmpty())return false
    for(i in 0..size-needle.size) {
        if(this[i]!=needle[0])continue
        if(needle.indices.all { this[i+it]==needle[it] })return true
    }
    return false
}

internal class RequestRecorder(context: Context,private val slot:String,private val engine:ModelEngine) {
    private val ctx=context.applicationContext
    fun sent(bytes:ByteArray,credential:String):((ContextUsage)->Unit)? {
        val id=LastRequests.sent(ctx,slot,engine,bytes,credential) ?: return null
        return { value-> LastRequests.measured(ctx,slot,id,value) }
    }
}
