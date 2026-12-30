package com.alky.aide

import com.alky.aide.engine.ExecutionContext
import com.alky.aide.engine.FileModeRequest
import com.alky.aide.engine.FileSignal
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskRecord
import com.alky.aide.engine.TaskStage

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class ExecutionLedgerTest {
    private fun id()=UUID.randomUUID().toString()
    private fun runProject(block:suspend CoroutineScope.(Workspace)->Unit)=runBlocking<Unit>{
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("ledgerProbe")=="yes")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val project=id()
        val folder=privateProjectDir(context,project)
        val root=folder.resolve("workspace")
        check(root.mkdirs())
        val storage=WorkspaceStorage.prefs(context)
        storage.edit().putString("root.$project",root.path).commit()
        try{block(Workspace(context,project))}
        finally{
            folder.deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(project))
            storage.edit().remove("root.$project").remove("opened.$project").commit()
        }
    }
    @Test fun workflowTaskOwnsBothTurnsAndRollsBackMultiStepEdits()=runProject {ws->
        val project=ws.projectId
        val app=ws.context
        val owner=ExecutionContext(project,"first","",id(),id(),background=true).let {it.copy(runId=it.taskId)}
        TaskLedger.begin(app,owner,TaskKind.Workflow,"test",coroutineContext.job)
        val snapshots=TurnSnapshots(ws.projectDir.resolve("chat-snapshots.git"),ws::file)
        ws.write("a.txt","initial")
        val names=mutableListOf<String>()
        repeat(2){ix->
            val turn=id()
            val parent=owner.copy(taskId=turn,turnId=turn)
            TaskLedger.begin(app,parent,TaskKind.Conversation,"本地助手",coroutineContext.job,owner.taskId)
            val tool=parent.child(id())
            names+=tool.taskId
            TaskLedger.begin(app,tool,TaskKind.Tool,"write_file",coroutineContext.job,turn)
            ToolRegistry.dispatch(app,tool,"write_file",setOf("write_file")){
                val files=FileToolSession(ws,null,snapshots)
                files.edit("write_file",JSONObject().put("path","a.txt").put("content","edit-"+ix),
                    DeviceAuthor("first",turn,tool.taskId,"write_file"),false){true}
            }
            ToolRegistry.finish(tool.taskId,"ok")
            TaskLedger.move(turn,TaskStage.Completed)
        }
        TaskLedger.move(owner.taskId,TaskStage.Completed)
        val history=TaskLedger.history(app,project)
        assertEquals(5,history.size)
        assertTrue(history.all {it.stage==TaskStage.Completed && it.context.runId==owner.taskId})
        assertEquals("edit-1",ws.readSource("a.txt"))
        for(name in names)assertEquals("a.txt",TaskLedger.files(app,name).single().path)
        val workflow=history.single {it.kind==TaskKind.Workflow}
        assertEquals(2,workflow.changes)
        assertEquals(1,TaskLedger.undo(ws,workflow))
        assertEquals("initial",ws.readSource("a.txt"))
    }
    @Test fun handleCasEventVisibilityAndPausedTaskCancellation()=runProject {ws->
        val project=ws.projectId
        val files=WorkspaceFiles(ws)
        assertSame(ws.checkoutLock,Workspace(ws.context,project).checkoutLock)
        val changed=async(start=CoroutineStart.UNDISPATCHED){files.watch().first()}
        files.open("a.txt",FileModeRequest.Write).apply {write("two".toByteArray());close()}
        assertEquals(FileSignal.Created,withTimeout(5000){changed.await()}.signal)
        val pending=files.open("a.txt",FileModeRequest.Append)
        pending.write("!".toByteArray())
        ws.write("a.txt","newer")
        assertThrows(IllegalStateException::class.java){pending.close()}
        assertEquals("newer",files.text("a.txt"))
        files.rename("a.txt","b.txt")
        assertEquals("newer",files.text("b.txt"))
        val owner=ExecutionContext(project,"first",id(),id())
        val started=CompletableDeferred<Unit>()
        val child=launch{
            TaskLedger.begin(ws.context,owner,TaskKind.Conversation,"test",coroutineContext.job)
            TaskLedger.pause(owner.taskId)
            started.complete(Unit)
            TaskLedger.checkpoint(owner)
            error("paused task executed")
        }
        started.await()
        assertEquals(TaskStage.Paused,TaskLedger.current(owner.taskId)?.stage)
        TaskLedger.cancel(owner.taskId)
        child.join()
        assertTrue(child.isCancelled)
        assertEquals(TaskStage.Cancelled,TaskLedger.history(ws.context,project).first().stage)
    }
    @Test fun recoveryNeverReplaysAndDoesNotKeepSecretsInLog()=runProject {ws->
        val id=id()
        val owner=ExecutionContext(ws.projectId,"first",id,id)
        val task=TaskRecord(owner,TaskKind.Script,"script",TaskStage.WaitingApproval,42L,43L)
        // Only an isolated test process opens a private replacement database here.
        val db=TaskStore(ws.context,"test-ledger-$id.db")
        try {
            db.put(task,null)
            db.close()
            assertEquals(TaskStage.Interrupted,db.records(ws.projectId).single().stage)
            assertEquals(listOf(TaskStage.WaitingApproval,TaskStage.Interrupted),db.log(id).map {it.first})
            db.close()
            assertEquals(2,db.log(id).size)
        }finally{
            db.close()
            android.database.sqlite.SQLiteDatabase.deleteDatabase(java.io.File(ws.context.noBackupFilesDir,"test-ledger-$id.db"))
        }
    }
    @Test fun rejectedBuildInvalidationAndRollbackDoNotPublishToLedger()=runProject {ws->
        val marker=ws.projectDir.resolve("current-build")
        check(marker.mkdir())
        val child=marker.resolve("busy").apply {writeText("x")}
        val files=WorkspaceFiles(ws)
        assertThrows(IllegalStateException::class.java){files.commitText("test",null,"unpublished")}
        assertNull(files.stat("test"))
        check(child.delete() && marker.delete())
        val record=scriptOwner(ws,"first")
        val writer=WorkspaceFiles(ws,author=DeviceAuthor("first",record.turnId,record.taskId,"test"))
        executeScript(ws,record,"system","test"){
            val lock=ws.checkoutLock.writeLock()
            lock.lock()
            try{
                assertThrows(IllegalStateException::class.java){
                    writer.publishBatch {
                        writer.commitText("test",null,"one")
                        writer.commit("test","one".toByteArray(),null)
                        error("compensated")
                    }
                }
            }finally{lock.unlock()}
            assertEquals(0,TaskLedger.current(record.taskId)?.changes)
        }
    }
}
