package com.alky.aide

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel

internal data class PromptTarget(val endpoint:String,val model:String,val engine:ModelEngine,val mode:AgentMode)
internal data class PendingPrompt(val text:String,val target:PromptTarget,val path:String="",
    val files:List<ChatAttachment> = emptyList(),val devices:List<DeviceChatFile> = emptyList(),
    val workspace:WorkspaceView?=null,val directory:String?=null,val folder:DeviceChatFolder?=null){
    // Stable for the life of this row, even if two prompts have identical text.
    val rowKey=Any()
    val queueable get()=ready && text.trimStart().takeWhile {!it.isWhitespace()} !in setOf("/device","/compact","/goal")
    val backgroundEligible get()=queueable && path.isEmpty() && files.isEmpty() && devices.isEmpty() &&
        workspace==null && folder==null && directory==null && !text.trimStart().startsWith("/")
    val label get()=text.trim().ifEmpty {(listOfNotNull(folder?.name)+devices.map {it.name}+files.map {it.displayLabel}).joinToString()}
    val ready get()=text.isNotBlank() || devices.isNotEmpty() || files.isNotEmpty() || folder!=null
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
        if(!item.queueable || position !in 0..waiting.size)return false
        waiting.add(position,item)
        return true
    }
    fun move(from:Int,to:Int):Boolean {
        if(from !in waiting.indices || to !in waiting.indices || from==to)return false
        waiting.add(to,waiting.removeAt(from))
        return true
    }
    fun edit(item:PendingPrompt,text:String):Boolean {
        val index=waiting.indexOfFirst {it===item}
        val updated=item.copy(text=text)
        if(index<0 || !updated.queueable)return false
        waiting[index]=updated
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
