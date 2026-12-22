package com.alky.aide

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel

internal data class PromptTarget(val endpoint:String,val model:String,val engine:ModelEngine,val mode:AgentMode)
internal data class PendingPrompt(val text:String,val target:PromptTarget,val path:String="",
    val files:List<ChatAttachment> = emptyList(),val devices:List<DeviceChatFile> = emptyList(),
    val workspace:WorkspaceView?=null){
    val label get()=text.trim().ifEmpty {devices.joinToString {it.name}}
    val ready get()=text.isNotBlank() || devices.isNotEmpty()
}

// Waiting prompts are not part of the transcript until send accepts them. Keep
// them across rotation, but never silently replay a turn on process restart.
internal class PromptQueues:ViewModel(){
    private val conversations=mutableMapOf<Pair<String,String>,PromptQueue>()
    fun get(project:String,thread:String)=conversations.getOrPut(project to thread){PromptQueue()}
}

internal class PromptQueue {
    val waiting=mutableStateListOf<PendingPrompt>()
    var paused by mutableStateOf(false)
    var choosing by mutableStateOf(false)
    val next get()=if(paused || choosing)null else waiting.firstOrNull()

    fun insert(position:Int,item:PendingPrompt):Boolean {
        if(!item.ready || position !in 0..waiting.size)return false
        waiting.add(position,item)
        return true
    }
    fun remove(index:Int){
        waiting.removeAt(index)
        if(waiting.isEmpty())paused=false
    }
    fun pause(){if(waiting.isNotEmpty())paused=true}
    fun accepted(item:PendingPrompt){
        check(waiting.firstOrNull()===item)
        remove(0)
        paused=false
    }
}

internal class PromptActions(val queue:PromptQueue,val draft:PendingPrompt,
    val insert:(Int,PendingPrompt)->Boolean,val restore:(Int)->Unit)
internal val LocalPromptActions=compositionLocalOf<PromptActions?> {null}
