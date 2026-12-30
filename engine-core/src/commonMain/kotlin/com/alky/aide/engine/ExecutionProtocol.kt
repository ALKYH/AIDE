package com.alky.aide.engine

/** Pure data exchanged between clients. No Activity, Context, key, command or user message. */
enum class TaskStage {
    Queued, Running, WaitingApproval, WaitingInput, Paused, Completed, Failed, Cancelled, Interrupted;
    val terminal get()=this==Completed || this==Failed || this==Cancelled || this==Interrupted
    fun canMoveTo(next:TaskStage):Boolean=when {
        terminal -> false
        next.terminal -> true
        next==Queued -> false
        this==Queued -> next==Running || next==Paused
        else -> true
    }
}

enum class TaskKind { Conversation, Workflow, Tool, Script, Model }

data class ExecutionContext(
    val projectId:String, val conversationId:String, val turnId:String, val taskId:String,
    val workflowId:String="",val runId:String="",val toolCallId:String="",val background:Boolean=false
){
    fun child(id:String)=copy(taskId=id,toolCallId=id)
    fun change(tool:String)=ChangeOrigin(projectId,conversationId,turnId,taskId,toolCallId,workflowId,runId,tool)
}

data class ChangeOrigin(
    val projectId:String,val conversationId:String,val turnId:String,val taskId:String,
    val toolCallId:String="",val workflowId:String="",val runId:String="",val tool:String=""
)

data class TaskRecord(
    val context:ExecutionContext,val kind:TaskKind,val name:String,val stage:TaskStage,
    val started:Long,val updated:Long,val parent:String="",val bytes:Long=0,val changes:Int=0
)

data class WorkEntry(val path:String,val directory:Boolean,val size:Long,val modified:Long)
enum class FileModeRequest { Read, Write, Append }
interface WorkHandle {
    val size:Long
    fun seek(offset:Long)
    fun read(buffer:ByteArray):Int
    fun write(data:ByteArray)
    fun close()
    fun discard()
}
interface FileSystem {
    fun stat(path:String):WorkEntry?
    fun list(path:String):List<WorkEntry>
    fun open(path:String,mode:FileModeRequest=FileModeRequest.Read):WorkHandle
    fun mkdir(path:String)
    fun rename(from:String,to:String)
    fun delete(path:String)
    fun rmdir(path:String)
}
enum class FileSignal { Created, Modified, Removed }
data class WorkEvent(val path:String,val signal:FileSignal,val origin:ChangeOrigin?,val bytes:Long)

data class ToolDescriptor(val id:String,val label:String,val group:String,val permissions:Set<String>)

object FileScope {
    fun validate(path:String,root:Boolean=false) {
        if(root && path.isEmpty())return
        require(path.length in 1..4096 && path.split('/').all {part->
            part.isNotBlank() && part.length<=255 && part!="." && part!=".." &&
                !part.equals(".git",true) && part.none {it.isISOControl() || it=='\\'}
        }){"无效的工作区路径"}
    }
    fun inside(root:String,path:String)=root.isEmpty() || root==path || path.startsWith("$root/")
}

/** Presentation-independent narrowing. No request may add capabilities to the candidate scope. */
object CapabilityScope {
    fun filter(candidates:Set<String>,denied:Set<String>,dependencies:Map<String,Set<String>>):Set<String> {
        val available=(candidates-denied).toMutableSet()
        do {
            val removed=available.removeAll {id->dependencies[id]?.any {it !in available}==true}
        } while(removed)
        return available
    }
}
