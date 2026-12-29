package com.alky.aide

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable internal fun toolRecord(actions:ChatTimeline,id:String):JSONObject {
    val raw by pref(actions.prefs,"call.$id","{}")
    return remember(id,raw){runCatching {JSONObject(raw).forToolDisplay()}.getOrDefault(JSONObject())}
}

/** Shared by transcript cards and the terminal inspector, including delegated Gradle jobs. */
@Composable internal fun toolOutput(actions:ChatTimeline,id:String,record:JSONObject,observe:Boolean=true):String {
    val delivery by pref(actions.prefs,"delivery.$id","")
    val detail=record.optString("detail")
    val phases=record.optString("progress")
    val tail=record.optString("tail")
    val running=record.optString("state")=="running"
    val path=record.optString("log")
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val progress by key(id,path) {
        produceState("",running,observe,tail,lifecycle) {
            if(!observe || path.isBlank() || (!running && tail.isNotBlank()))return@produceState
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
                do {
                    val next=withContext(Dispatchers.IO){
                        runCatching {readLogTail(File(path),24*1024)}.getOrDefault("")
                    }
                    if(running || next.isNotBlank())value=next
                    if(running)delay(450)
                }while(running)
            }
        }
    }
    return remember(detail,phases,delivery,tail,progress,running){
        val text=when {
            phases.isBlank()->detail
            running->phases
            else->"$phases\n\n$detail"
        }
        listOf(text,if(running)progress else tail.ifBlank {progress},delivery)
            .filter(String::isNotBlank).distinct().joinToString("\n")
    }
}
