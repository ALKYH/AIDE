package com.alky.aide

import com.alky.aide.engine.ExecutionContext
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskStage
import com.alky.aide.engine.ToolDescriptor

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class ActiveExecution(val owner:ExecutionContext):AbstractCoroutineContextElement(Key){
    companion object Key:CoroutineContext.Key<ActiveExecution>
}
internal data class ToolEvent(val owner:ExecutionContext,val tool:String,val stage:TaskStage)
internal class AgentTool(val id:String,private val raw:String){
    val definition get()=JSONObject(raw)
    val parameters get()=definition.getJSONObject("function").getJSONObject("parameters")
    val description get()=definition.getJSONObject("function").optString("description")
    val policy get()=reviewTool(id)
    val descriptor get()=ToolDescriptor(id,policy?.title ?: id,policy?.group ?: "对话交互",
        when(id){
            "transform_media","replace_at"->setOf("read_file","write_file")
            "create_document"->setOf("write_file")
            "read_lines","inspect_asset","search_source","git_diff"->setOf("read_file")
            else->setOf(policy?.id ?: id)
        })
    suspend fun <T> execute(app:Context,owner:ExecutionContext,handler:suspend ()->T):T{
        TaskLedger.checkpoint(owner)
        check(TaskLedger.current(owner.taskId)?.context==owner){"工具调用已过期"}
        val denied=app.getSharedPreferences("studio",0).getString("agentDeniedTools","").orEmpty()
        check(ToolRegistry.enabled(id,denied)){"此工具或其依赖已停用"}
        return withContext(ActiveExecution(owner)){
            RuntimeRegistry.execute(app,owner.projectId,owner.taskId,id,handler)
        }
    }
}

internal object ToolRegistry {
    val catalog by lazy { toolSchemas.mapValues {(id,raw)->AgentTool(id,raw)} }
    val events=ExecutionEvents.tasks.filter {it.kind==TaskKind.Tool}.map {ToolEvent(it.context,it.name,it.stage)}
    fun enabled(id:String,deniedIds:String):Boolean {
        if(deniedIds.isBlank())return true
        val denied=deniedIds.split(',').mapTo(mutableSetOf()){reviewTool(it)?.id ?: it}
        val name=reviewTool(id)?.id ?: id
        if(name in denied || toolDependencies[name].orEmpty().any {it in denied})return false
        return when(name){
            "list_root" -> "list_files" !in denied
            termuxPackagesTool -> "terminal_command" !in denied
            "sandbox_build" -> "gradle_build" !in denied
            "read_lines","search_source","git_diff",previewFileTool -> "read_file" !in denied
            inspectApkTool -> "list_artifacts" !in denied
            else -> true
        }
    }
    fun schema(allowed:Set<String>)=JSONArray().apply {
        catalog.forEach {(id,tool)->if(id in allowed)put(tool.definition)}
    }
    suspend fun <T> dispatch(app:Context,owner:ExecutionContext,name:String,allowed:Set<String>,handler:suspend ()->T):T{
        val tool=catalog[name] ?: reviewTool(name)?.id?.let(catalog::get)
        check(tool!=null && name in allowed){"当前执行范围未提供工具 $name"}
        try {
            return tool.execute(app,owner,handler)
        }catch(error:Throwable){
            TaskLedger.move(owner.taskId,if(error is CancellationException || error is ToolDenied)TaskStage.Cancelled else TaskStage.Failed)
            throw error
        }
    }
    fun finish(id:String,state:String){
        val stage=when(state){"ok"->TaskStage.Completed;"stopped"->TaskStage.Cancelled;else->TaskStage.Failed}
        TaskLedger.move(id,stage)
    }
}

internal suspend fun <T> waitingForUser(stage:TaskStage,action:suspend ()->T):T{
    val owner=currentCoroutineContext()[ActiveExecution]?.owner ?: return action()
    TaskLedger.move(owner.taskId,stage)
    return try{action()}finally{TaskLedger.move(owner.taskId,TaskStage.Running)}
}
