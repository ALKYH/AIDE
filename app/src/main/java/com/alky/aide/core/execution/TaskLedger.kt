package com.alky.aide

import com.alky.aide.engine.ChangeOrigin
import com.alky.aide.engine.ExecutionContext
import com.alky.aide.engine.FileSignal
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskRecord
import com.alky.aide.engine.TaskStage
import com.alky.aide.engine.WorkEvent

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import kotlin.concurrent.write

internal object TaskLedger {
    private val worker=Executors.newSingleThreadExecutor {r->Thread(r,"aide-task-store").apply {isDaemon=true}}.asCoroutineDispatcher()
    private val writer=CoroutineScope(worker+SupervisorJob())
    @Volatile private var database:TaskStore?=null
    private fun store(context:Context)=database ?: synchronized(this){
        database ?: TaskStore(context.applicationContext).also {database=it}
    }
    private data class Active(var record:TaskRecord,val job:Job,var gate:CompletableDeferred<Unit>?=null,var hook:DisposableHandle?=null)
    private val live=mutableMapOf<String,Active>()
    private val version=MutableStateFlow(0L)
    val revision=version.asStateFlow()
    private fun publish(value:TaskRecord,event:WorkEvent?=null){
        if(event==null)ExecutionEvents.stage(value)
        val db=checkNotNull(database)
        writer.launch {
            try{db.put(value,event);version.value++}
            catch(e:Exception){android.util.Log.w("AideTasks","Cannot persist task state",e)}
        }
    }
    suspend fun history(context:Context,project:String,query:String="")=withContext(worker){store(context).records(project,query=query.trim().take(512))}
    suspend fun historyItem(context:Context,project:String,task:String)=withContext(worker){
        store(context).records(project,task=task).singleOrNull()
    }
    suspend fun earlierTurns(context:Context,id:String)=withContext(worker){store(context).earlierTurns(id)}
    suspend fun earlierPaths(context:Context,id:String)=withContext(worker){store(context).earlierPaths(id)}
    suspend fun turnDuration(context:Context,id:String)=withContext(worker){store(context).turnDuration(id)}
    suspend fun bookmark(context:Context,id:String)=withContext(worker){store(context).bookmark(id)}
    suspend fun effects(context:Context,id:String)=withContext(worker){store(context).effects(id)}
    suspend fun saveBookmark(context:Context,id:String,value:TurnCheckpoint,previous:String?,effect:String?)=withContext(worker){
        store(context).saveBookmark(id,value,previous,effect)
    }
    suspend fun log(context:Context,id:String)=withContext(worker){store(context).log(id)}
    suspend fun outputVersions(context:Context,id:String,paths:List<String>)=withContext(worker){
        store(context).outputVersions(id,paths)
    }
    suspend fun files(context:Context,id:String)=withContext(worker){store(context).files(id)}
    @Synchronized fun begin(context:Context,owner:ExecutionContext,kind:TaskKind,name:String,job:Job,parent:String=""){
        store(context)
        val now=System.currentTimeMillis()
        val row=TaskRecord(owner,kind,name,TaskStage.Queued,now,now,parent)
        check(owner.taskId !in live)
        live[owner.taskId]=Active(row,job)
        publish(row)
        move(owner.taskId,TaskStage.Running)
        live[owner.taskId]?.hook=job.invokeOnCompletion {cause->
            move(owner.taskId,when(cause){null->TaskStage.Completed;is CancellationException->TaskStage.Cancelled;else->TaskStage.Failed})
        }
    }
    @Synchronized fun move(id:String,next:TaskStage){
        val active=live[id] ?: return
        val record=active.record
        if(!record.stage.canMoveTo(next) || record.stage==next)return
        if(active.gate!=null && !next.terminal && next!=TaskStage.Paused)return
        active.record=record.copy(stage=next,updated=System.currentTimeMillis())
        publish(active.record)
        if(next.terminal){
            live.remove(id)?.hook?.dispose()
            active.gate?.complete(Unit)
            live.values.filter {it.record.parent==id}.map {it.record.context.taskId}.forEach {move(it,next)}
        }
    }
    @Synchronized fun current(id:String):TaskRecord?=live[id]?.record
    @Synchronized fun origin(project:String,author:DeviceAuthor):ChangeOrigin{
        val item=live[author.call] ?: live[author.turn]
        val owner=item?.record?.context ?: ExecutionContext(project,author.thread,author.turn,author.call.ifEmpty {author.turn},toolCallId=author.call)
        return owner.change(author.tool)
    }
    @Synchronized fun changed(event:WorkEvent,origin:ChangeOrigin){
        val ids=setOf(origin.taskId,origin.turnId,origin.runId)
        for(id in ids){
            val item=live[id] ?: continue
            val row=item.record
            item.record=row.copy(changes=row.changes+1,bytes=row.bytes+event.bytes,updated=System.currentTimeMillis())
            publish(item.record,event)
        }
    }
    @Synchronized fun pause(id:String){
        val owner=live[id] ?: return
        if(owner.record.stage!=TaskStage.Running)return
        owner.gate=CompletableDeferred()
        move(id,TaskStage.Paused)
    }
    @Synchronized fun resume(id:String){
        val owner=live[id] ?: return
        val gate=owner.gate ?: return
        owner.gate=null
        move(id,TaskStage.Running)
        gate.complete(Unit)
    }
    suspend fun checkpoint(context:ExecutionContext){
        for(id in setOf(context.runId,context.turnId,context.taskId)){
            synchronized(this){live[id]?.gate}?.await()
            currentCoroutineContext().ensureActive()
        }
    }
    fun cancel(id:String){
        val job=synchronized(this){live[id]?.job} ?: return
        job.cancel(CancellationException("已从任务记录停止"))
    }
    suspend fun undo(ws:Workspace,row:TaskRecord):Int=withContext(worker){
        val owner=row.context
        require(owner.projectId==ws.projectId && row.stage.terminal)
        check(synchronized(TaskLedger){live.values.none {it.record.context.projectId==ws.projectId}}){"项目仍有运行中的任务"}
        val turns=if(row.kind==TaskKind.Workflow){
            val all=store(ws.context).records(ws.projectId,owner.runId)
            val children=all.filter {it.kind==TaskKind.Conversation && it.context.conversationId==owner.conversationId}
            check(children.sumOf {it.changes}==row.changes){"记录不完整，无法整组撤销"}
            children.map {it.context.turnId}
        }else listOf(owner.turnId)
        val affected=store(ws.context).files(owner.taskId)
        val call=if(row.kind==TaskKind.Tool)owner.toolCallId else ""
        ws.checkoutLock.write {
            if(!ws.isDeviceProject)ws.invalidateBuild()
            val count=if(ws.isDeviceProject)DeviceJournal(DeviceFiles(ws)).undoGroup(owner.conversationId,turns,call)
            else TurnSnapshots(ws.projectDir.resolve("chat-snapshots.git"),ws::file).undoGroup(owner.conversationId,turns,call)
            if(count>0){
                affected.forEach {file->
                    val kind=when(file.signal){
                        FileSignal.Created->FileSignal.Removed
                        FileSignal.Removed->FileSignal.Created
                        FileSignal.Modified->FileSignal.Modified
                    }
                    Workspaces.notify(ws.projectId,WorkEvent(file.path,kind,null,0L))
                }
            }
            count
        }
    }
}
