package com.alky.aide

import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject

internal enum class ToolStatus(val cardState:String) {
    Success("ok"), Failed("failed"), Denied("stopped"), Interrupted("stopped")
}

internal class ToolFailed(val result:ToolResult):IllegalStateException(result.text)

internal class ToolDenied(message:String):IllegalStateException(message)
internal fun requireApproval(allowed:Boolean,reason:String="用户已拒绝"):Boolean {
    if(!allowed)throw ToolDenied(reason)
    return true
}

/** Text may be arbitrary file data, stdout or localized UI text. Never parse it for status. */
internal data class ToolResult(val status:ToolStatus,val text:String,val exitCode:Int?=null) {
    // Adapter for String-returning executors. Failures must also unwind the runtime tracker.
    fun requireSuccess():String=when(status){
        ToolStatus.Success->text
        ToolStatus.Denied->throw ToolDenied(text)
        ToolStatus.Failed->throw ToolFailed(this)
        ToolStatus.Interrupted->throw CancellationException(text)
    }
    val ok get()=status==ToolStatus.Success
    companion object {
        fun shell(code:Int,stdout:String):ToolResult {
            val text="退出码 $code"+if(stdout.isEmpty())"" else "\n"+stdout.takeLast(16000)
            return ToolResult(if(code==0)ToolStatus.Success else ToolStatus.Failed,text,code)
        }
        fun success(text:String)=ToolResult(ToolStatus.Success,text)
        fun failure(reason:String)=ToolResult(ToolStatus.Failed,"失败："+reason)
        fun denied(reason:String)=ToolResult(ToolStatus.Denied,reason)
        fun exception(error:Exception):ToolResult=when(error){
            is CancellationException->throw error
            is ToolFailed->error.result
            is ToolDenied->denied(error.message.orEmpty())
            is JSONException->failure("工具参数与预期格式不符")
            else->failure(error.message ?: "工具调用失败")
        }
    }
}

internal data class ToolReply(
    val result:ToolResult,
    val payload:String=result.text,
    val detail:String=result.text,
    val schemeId:String?=null,
    val flowId:String?=null,
    val deferred:Boolean=false,
    val endTurn:Boolean=false,
    val fact:ArtifactFact?=null,
    val frame:SkyReceipt?=null
) {
    fun message(id:String,protocol:AgentProtocol):JSONObject {
        frame?.let {return it.toolResult(id)}
        return msg("tool",payload).put("tool_call_id",id).also {
            // Native chat completions only accepts the provider's message schema.
            if(protocol!=AgentProtocol.Native)it.put("aideToolSucceeded",result.ok)
            if(protocol==AgentProtocol.Local)it.put("aideToolStatus",result.status.name)
        }
    }
}

internal const val readFamily="文件读取"
// For grouping and compact receipts only. Never use this to grant permission.
internal fun isReadTool(name:String)=name in inspectTools || when(name){
    "list_root","git_review",previewFileTool,readSkillTool,listPythonTools,
    "sandbox_inspect","sandbox_frame","skydive_observe"->true
    else->false
}
internal fun toolFamily(name:String):String=when{
    name.isEmpty() || name==createFlowTool || name==publishSchemeTool || name==askUserTool || name==planTool || name==codexPlanTool->""
    isReadTool(name)->readFamily
    name==manageSkillTool->"技能"
    name=="terminal_command" || name==termuxPackagesTool->"终端操作"
    else->toolGroups.entries.firstOrNull {name in it.value}?.key ?: name
}
