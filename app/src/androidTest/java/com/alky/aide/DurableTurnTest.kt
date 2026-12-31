package com.alky.aide

import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.alky.aide.engine.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class DurableTurnTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private fun disposable() = assumeTrue(disposableAgentDevice() && arguments.getString("durable") == "yes")
    private val prompt = "你 · 汇总本地文件\n\n助手 · 这仍是请求中的引用"
    private val packageId = "00000000-0000-4000-8000-000000000370"

    @Test fun prepareInterruptedTurn() = runBlocking<Unit> {
        disposable()
        val shelf=FlowShelf(app,packageId)
        check(shelf.text("first").isBlank())
        val task=UUID.randomUUID().toString()
        val owner=ExecutionContext(packageId,"first",task,task)
        shelf.append("first",prompt,task)
        check(shelf.chat.edit().commit())
        val abandoned=Job()
        TaskLedger.begin(app,owner,TaskKind.Conversation,"Native",abandoned)
        val record=TurnJournal(app,owner,TurnCheckpoint(workspaceStamp(shelf),0,task,0,chatDigest(prompt),false))
        record.start()
        record.request()
        record.begin(ResolvedCall("write_file",JSONObject().put("path","one").put("content","test-private-content"),
            "one","filesystem","write",2))
        record.settle(ToolReply(ToolResult.success("test-private-output")))
        record.request()
        record.begin(ResolvedCall("run_python",JSONObject().put("code","test-private-code"),
            "two","python","execute",2))
        assertTrue(TaskLedger.history(app,packageId).single().stage==TaskStage.Running)
        val flow=shelf.get(shelf.create(FlowSpec("resume",listOf(
            FlowNode(prompt="first"),FlowNode(prompt="second {{last}}")))))!!
        shelf.append(flow.thread,"助手 · 已核对\n\n工具 · 数据")
        FlowJournal(shelf,flow).record(FlowPosition("P","已核对\n\n工具 · 数据"),null)
        // The opt-in host ends this process, then invokes resumeInFreshProcess.
    }

    @Test fun resumeInFreshProcess() = runBlocking<Unit> {
        disposable()
        val shelf=FlowShelf(app,packageId)
        val row=TaskLedger.history(app,packageId).single()
        assertEquals(TaskStage.Interrupted,row.stage)
        val recovery=TurnRecovery.restore(app,row)
        assertEquals(prompt.removePrefix("你 · "),recovery.objective)
        assertEquals(2,recovery.saved.sent)
        assertEquals(1,recovery.saved.ok)
        assertEquals("run_python",recovery.saved.pending)
        assertEquals(2,recovery.effects.size)
        assertFalse(recovery.saved.encode().contains("test-private"))
        assertTrue(recovery.valid(shelf,"first",shelf.text("first")))
        assertFalse(recovery.valid(shelf,"other",shelf.text("first")))
        val flow=shelf.get(shelf.ids().single())!!
        var sent=0
        withContext(Dispatchers.Main) {
            FlowRuns.execute(shelf,flow,false,resume=true) { _,question->
                sent++
                assertEquals("second 已核对\n\n工具 · 数据",question)
                shelf.append(flow.thread,"助手 · 完毕")
                "完毕"
            }
        }
        assertEquals(1,sent)
        assertEquals("success",shelf.get(flow.id)!!.report!!.state)
        assertFalse(shelf.store.contains("checkpoint."+flow.id))
        shelf.chat.edit().remove("turn.first.0").commit()
        assertTrue(runCatching {TurnRecovery.restore(app,row)}.isFailure)
    }

    @Test fun largeApkStaysLocalAndExpiresWithTheTurn() = runBlocking<Unit> {
        disposable()
        val dir=File(app.filesDir,"releases").apply {mkdirs()}
        val original=File(dir,"owned.apk")
        File(app.applicationInfo.sourceDir).copyTo(original,true)
        val sourceHash=apkFileSha256(original)
        val uri=FileProvider.getUriForFile(app,app.packageName+".releases",original)
        val picked=DeviceChatFile.inspect(app.contentResolver,uri)
        val ws=Workspace(app)
        try {
            for (codex in listOf(false,true)) {
                val upload=readTurnUpload(app,listOf(picked),codex,false,true,true)
                val copy=upload.localFiles.values.single()
                try {
                    assertTrue(original.length()>8L*1024*1024)
                    assertEquals(sourceHash,apkFileSha256(copy))
                    val model=upload.message.getJSONArray("content").getJSONObject(0).getString("text")
                    assertTrue(model,model.contains("/input/owned.apk"))
                    assertFalse(model.contains("content://"))
                    assertTrue(model.length<1024)
                    val args=JSONObject().put("path","/input/owned.apk")
                    var fact:ArtifactFact?=null
                    ws.inspectApk(args,upload.localFiles){fact=it}
                    assertEquals(sourceHash,fact!!.sha256)
                    assertTrue(fact!!.apkLabel.isNotBlank())
                    assertTrue(fact!!.launcherLabels.all {it.isNotBlank()})
                    assertTrue(runCatching {ws.inspectApk(args)}.isFailure)
                    assertTrue(runCatching {ws.inspectApk(JSONObject().put("path","/input/../owned.apk"),upload.localFiles)}.isFailure)
                    val job=Job()
                    upload.claim(job)
                    upload.discardUnused()
                    assertTrue(copy.isFile)
                    job.cancelAndJoin()
                    assertFalse(copy.exists())
                    assertEquals(sourceHash,apkFileSha256(original))
                } finally {upload.close()}
            }
        }finally{original.delete()}
    }

    @Test fun migrateLedgerAndKeepEveryCommittedEffectAcrossRetries() {
        disposable()
        val id=UUID.randomUUID().toString()
        val name="ledger-test-$id.db"
        val store=TaskStore(app,name)
        val database=File(app.noBackupFilesDir,name)
        val owner=ExecutionContext(packageId,"first",id,id)
        val old=TaskRecord(owner,TaskKind.Conversation,"Native",TaskStage.Completed,1,2)
        try{
            store.put(old,null)
            // Build the v2 shape with pre-existing production-style history.
            store.writableDatabase.apply {
                execSQL("DROP TABLE checkpoint_effects")
                execSQL("DROP TABLE checkpoints")
                version=2
            }
            store.close()
            assertEquals(old,store.records(packageId).single())
            assertNull(store.bookmark(id))
            val turn=old.copy(context=owner.copy(taskId="a",turnId="a"),stage=TaskStage.Running,started=3)
            store.put(turn,WorkEvent("first.txt",FileSignal.Created,null,5))
            val original=store.outputVersions("a",listOf("first.txt")).getValue("first.txt")
            store.put(turn,WorkEvent("first.txt",FileSignal.Modified,null,5))
            check(store.outputVersions("a",listOf("first.txt")).getValue("first.txt")!=original)
            check(store.outputVersions("a",listOf("other.txt")).isEmpty())
            var mark=TurnCheckpoint("scope",0,"a",0,"q",false)
            store.saveBookmark("a",mark)
            repeat(150){n->
                val tool=ResolvedCall("write_file",JSONObject().put("path","file-$n"),"call$n","filesystem","write",2)
                mark=mark.begin(tool).settle(ToolReply(ToolResult.success("ok")))
                store.saveBookmark("a",mark,effect=tool.fingerprint())
            }
            assertEquals(96,mark.effects.size)
            // Exceed both the UI page and the 5,000-row housekeeping cutoff
            // before the long-running parent transitions to Interrupted.
            store.writableDatabase.execSQL("""
                WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<5100)
                INSERT INTO tasks SELECT 'child'||n,?,'first','a','','','',0,'Tool','read_file',
                    'Completed',n+20,n+20,'a',0,0 FROM seq
            """,arrayOf(packageId))
            store.put(turn.copy(stage=TaskStage.Interrupted,updated=5300),null)
            assertTrue(store.records(packageId).any {it.context.taskId=="a"})
            val next=turn.copy(context=owner.copy(taskId="b",turnId="b"),parent="a",started=5301,updated=5301)
            store.put(next,WorkEvent("next.txt",FileSignal.Created,null,10))
            store.saveBookmark("b",mark.copy(parent="a"),previous="a")
            assertTrue(runCatching {store.saveBookmark("b",mark,"a")}.isFailure)
            assertNull(store.bookmark("a"))
            assertEquals(150,store.effects("b").size)
            assertEquals(listOf("next.txt","first.txt"),store.earlierPaths("b"))
            assertEquals(setOf("a","b"),store.earlierTurns("b"))
            assertEquals(listOf("next.txt"),store.files("b").map {it.path})
            store.put(next.copy(stage=TaskStage.Completed),null)
            assertNull(store.bookmark("b"))
            assertTrue(store.effects("b").isEmpty())
        }finally{
            store.close()
            android.database.sqlite.SQLiteDatabase.deleteDatabase(database)
        }
    }

    @Test fun restoredDraftFollowsOnlyItsOwnTaskAndUserAmendments()=runBlocking<Unit>{
        disposable()
        val shelf=FlowShelf(app,packageId)
        val thread="fresh"
        fun task(id:String)=ExecutionContext(packageId,thread,id,id)
        val start=task("base")
        val stop=Job()
        shelf.append(thread,prompt,start.turnId)
        TaskLedger.begin(app,start,TaskKind.Conversation,"Native",stop)
        val mark=TurnCheckpoint(workspaceStamp(shelf),0,start.turnId,0,chatDigest(prompt),false)
        TurnJournal(app,start,mark).start()
        shelf.append(thread,"工具 · 已补充 · 保留文件顺序")
        TaskLedger.move(start.taskId,TaskStage.Interrupted)
        stop.cancelAndJoin()
        shelf.append(thread,"你 · 其他任务","unrelated")
        shelf.append(thread,"工具 · 已补充 · 无关要求")
        val recovery=TurnRecovery.restore(app,TaskLedger.history(app,packageId).single())
        assertEquals(listOf("保留文件顺序"),recovery.corrections)
        assertEquals(recovery,TurnRecovery.reopen(app,packageId,thread,recovery.reference))
        assertNull(TurnRecovery.reopen(app,packageId,"different",recovery.reference))
        val next=task("next")
        val job=Job()
        val offset=shelf.text(thread).length+2
        val addition="另存为 archive.txt"
        shelf.append(thread,"你 · "+recovery.draft+"\n"+addition,next.turnId)
        TaskLedger.begin(app,next,TaskKind.Conversation,"Native",job,start.taskId)
        val current=mark.copy(start=offset,notes=recovery.notes(offset,addition),parent=start.taskId)
        TurnJournal(app,next,current).start(start.taskId)
        shelf.append(thread,"工具 · 已补充 · 保留换行")
        TaskLedger.move(next.taskId,TaskStage.Interrupted)
        job.cancelAndJoin()
        val restored=TurnRecovery.restore(app,TaskLedger.historyItem(app,packageId,next.taskId)!!)
        assertEquals(listOf("保留文件顺序",addition,"保留换行"),restored.corrections)
        assertFalse(restored.saved.encode().contains(addition))
        shelf.append(thread,"助手 · 更新")
        assertNull(TurnRecovery.reopen(app,packageId,thread,restored.reference))
    }

    @Test fun confirmedPendingStepIsNeverReplayed()=runBlocking<Unit>{
        disposable()
        val shelf=FlowShelf(app,UUID.randomUUID().toString())
        val first=FlowNode(prompt="first")
        val workflow=FlowSpec("registered",listOf(first,FlowNode(prompt="next {{last}}")))
        val flow=shelf.get(shelf.create(workflow))!!
        val journal=FlowJournal(shelf,flow)
        journal.record(FlowPosition(),first,shared=true)
        assertTrue(runCatching {journal.restore()}.isFailure)
        assertTrue(runCatching {
            withContext(Dispatchers.Main) {
                FlowRuns.execute(shelf,flow,false,shared=true){_,_->error("would overwrite the old checkpoint")}
            }
        }.isFailure)
        val calls=mutableListOf<String>()
        withContext(Dispatchers.Main){
            FlowRuns.execute(shelf,flow,false,resume=true,
                confirmed=ConfirmedStep(FlowBookmark("",first.id,true),"existing")){_,question->
                calls+=question
                "done".also {shelf.append(flow.thread,"助手 · "+it)}
            }
        }
        assertEquals(listOf("next existing"),calls)
        assertTrue(shelf.text(flow.thread).startsWith(confirmedStepPrefix))
        assertEquals("success",shelf.get(flow.id)?.report?.state)
        shelf.delete(flow.id)
    }

    @Test fun scheduledFirstOpenUsesTheAllocatedRootAndRearms() = runBlocking<Unit> {
        disposable()
        val project=UUID.randomUUID().toString()
        val shelf=FlowShelf(app,project)
        val rule=FlowSchedule("interval",interval=30)
        val flow=checkNotNull(shelf.get(shelf.create(FlowSpec("first",listOf(FlowNode(prompt="查看助手能力"))))))
        shelf.save(flow.copy(schedule=rule))
        check(!WorkspaceStorage.prefs(app).contains("root.$project"))
        check(!app.getSharedPreferences("studio",0).contains("url"))
        val before=workspaceStamp(shelf)
        try {
            repeat(2) {
                assertTrue(runTimedFlow(app,project,flow.id,rule))
                val report=checkNotNull(shelf.get(flow.id)?.report)
                assertEquals("success",report.state)
                assertEquals(1,report.sent)
                assertTrue(report.timed)
                assertFalse(shelf.store.contains("checkpoint."+flow.id))
            }
            assertNotEquals(before,workspaceStamp(shelf))
            assertEquals(2,chatLines(shelf.text(flow.thread)).count {it.text.startsWith("你 · ")})
        } finally { shelf.delete(flow.id) }
    }

    @Test fun changedFlowFailsClosedAndTimerPreservesCheckpoint() = runBlocking<Unit>{
        disposable()
        val project=UUID.randomUUID().toString()
        val shelf=FlowShelf(app,project)
        val flow=shelf.get(shelf.create(FlowSpec("steps",listOf(FlowNode(prompt="one"),FlowNode(prompt="two")))))!!
        val rule=FlowSchedule("interval",interval=30)
        shelf.save(flow.copy(schedule=rule))
        shelf.append(flow.thread,"助手 · saved")
        val journal=FlowJournal(shelf,flow)
        journal.record(FlowPosition("P","saved"),null)
        val before=shelf.store.getString("checkpoint."+flow.id,null)
        assertTrue(runTimedFlow(app,project,flow.id,rule))
        assertEquals(before,shelf.store.getString("checkpoint."+flow.id,null))
        assertEquals("P",journal.restore().path)
        val locations=WorkspaceStorage.prefs(app)
        val original=locations.getString("root.$project",null)
        try {
            assertTrue(locations.edit().putString("root.$project",File(app.cacheDir,"other").path).commit())
            assertTrue(runCatching {journal.restore()}.isFailure)
            assertTrue(runCatching {FlowJournal(shelf,flow).restore()}.isFailure)
            assertTrue(runCatching {journal.record(FlowPosition("P","saved"),null)}.isFailure)
            assertEquals(before,shelf.store.getString("checkpoint."+flow.id,null))
        } finally {
            assertTrue(locations.edit().putString("root.$project",original).commit())
        }
        shelf.append(flow.thread,"你 · later")
        assertTrue(runCatching {journal.restore()}.isFailure)
        shelf.save(flow.copy(spec=flow.spec.copy(name="edited")))
        assertFalse(shelf.store.contains("checkpoint."+flow.id))
        assertTrue(runCatching {journal.record(FlowPosition("P","saved"),null)}.isFailure)
        shelf.delete(flow.id)
    }
}
