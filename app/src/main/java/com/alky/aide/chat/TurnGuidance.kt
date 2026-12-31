package com.alky.aide

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** Owned by one turn on the UI dispatcher. A running tool is never cancelled by
 * a clarification. Only an outstanding inference is safe to supersede. */
internal class TurnGuidance {
    private val pending=mutableListOf<String>()
    private var request:Deferred<JSONObject>?=null
    private var closed=false
    val changed get()=pending.isNotEmpty()

    fun insert(text:String):Boolean {
        if(closed || text.isBlank())return false
        pending.add(text.trim())
        request?.cancel()
        return true
    }

    fun applyTo(history:JSONArray,update:(String)->Unit={}){
        pending.forEach(update)
        for(text in pending)history.put(msg("user","本轮补充要求（优先于之前冲突的要求）：\n"+text))
        pending.clear()
    }

    suspend fun infer(history:JSONArray,call:suspend (JSONArray)->JSONObject):JSONObject?=supervisorScope {
        check(!closed && request==null)
        if(changed)return@supervisorScope null
        // A disconnected HTTP worker can briefly outlive its awaiter. Do not
        // let it iterate the mutable array while inserting new user messages.
        val snapshot=JSONArray().apply {for(i in 0 until history.length())put(history.get(i))}
        val job=async(Dispatchers.IO){call(snapshot)}
        request=job
        try {
            job.await().takeUnless {changed}
        }catch(e:Exception){
            ensureActive()
            if(!changed)throw e
            null
        }finally{request=null}
    }

    fun close(){closed=true;pending.clear();request?.cancel()}
}

internal class SchemeGuide(val title:String,val start:()->Unit,val close:()->Unit)
