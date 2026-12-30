package com.alky.aide

import com.alky.aide.engine.ExecutionContext
import com.alky.aide.engine.TaskKind

import android.content.Context
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal fun conversationOwner(project:String,thread:String,turn:String,flow:FlowLive?):ExecutionContext=
    ExecutionContext(project,thread,turn,turn,flow?.id.orEmpty(),flow?.runId.orEmpty(),background=flow?.timed==true)

internal suspend fun TurnEngine.runModel(
    app:Context,owner:ExecutionContext,history:JSONArray,allowed:Set<String>,text:(String)->Unit
):JSONObject {
    TaskLedger.checkpoint(owner)
    return RuntimeRegistry.execute(app,owner.projectId,owner.taskId,if(this is CodexAgent)"codex" else "native"){
        next(history,allowed,text)
    }
}

internal fun scriptOwner(ws:Workspace,thread:String):ExecutionContext{
    val id=java.util.UUID.randomUUID().toString()
    return ExecutionContext(ws.projectId,thread,id,id,toolCallId=id)
}

internal suspend fun <T> executeScript(ws:Workspace,owner:ExecutionContext,tool:String,title:String,body:suspend ()->T):T=coroutineScope {
    TaskLedger.begin(ws.context,owner,TaskKind.Script,title,coroutineContext.job)
    withContext(ActiveExecution(owner)){
        RuntimeRegistry.execute(ws.context,ws.projectId,owner.taskId,tool,body)
    }
}
