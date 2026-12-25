package com.alky.aide

import android.os.Environment
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class DeviceJournalTest {
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val a=DeviceAuthor("first","one","a","write_file","tools")
    private val b=DeviceAuthor("second","two","b","replace_at")
    private val path="home/任务.txt"
    private val base="title\ntheme = day\nlineHeight = 1.2\nmargin = 12\n"
    private val night=base.replace("day","night")
    private fun project(run:(DeviceJournal)->Unit){
        val id=UUID.randomUUID().toString()
        ctx.getSharedPreferences(projectPrefs(id),0).edit().putString("projectType","general").commit()
        val ws=Workspace(ctx,id)
        val journal=DeviceJournal(DeviceFiles(ws))
        try {run(journal)} finally {
            journal.clearHistory()
            ws.root.deleteRecursively()
            privateProjectDir(ctx,id).deleteRecursively()
            File(ctx.cacheDir,"builds/$id").deleteRecursively()
            File(ctx.filesDir,"releases/$id").deleteRecursively()
            ctx.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(ctx).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }
    private fun DeviceJournal.update(before:String?,after:String?,author:DeviceAuthor,at:String=path)=
        save(at,before?.toByteArray(),after?.toByteArray(),author)
    private fun DeviceJournal.read(at:String=path)=files.read(at)?.decodeToString()

    @Test fun agentEventsFollowLastChangedTurnAndKeepOriginalOperationsAfterUndo()=project {j->
        val next=a.copy(turn="next",call="create")
        val other="home/资料.txt"
        val old=j.update(null,base,a)
        val created=j.update(null,"初稿",next,other)
        val revised=j.update("初稿","修订",next.copy(call="edit"),other)
        val latest=j.update(base,night,next.copy(call="theme"))
        val ids=listOf(latest,revised,created)
        // Neither a manual save nor an identically named turn in a different
        // conversation is part of the selected agent's scope.
        j.update(null,"手动",DeviceAuthor(),"home/手动.txt")
        j.update(null,"编辑器",DeviceAuthor(thread=a.thread,tool="采纳助手建议"),"home/采纳.txt")
        val foreign=j.update(null,"另一个对话",b.copy(turn=next.turn),"home/其他.txt")
        assertEquals(ids,j.agentEvents(a.thread).map {it.id})
        assertEquals(ids,j.agentEvents(a.thread,next.turn).map {it.id})
        assertEquals(listOf(old),j.agentEvents(a.thread,a.turn).map {it.id})
        assertEquals(listOf(foreign),j.agentEvents(b.thread).map {it.id})
        assertTrue(j.agentEvents(a.thread,"read-only").isEmpty())
        assertTrue(j.agentEvents(a.thread,"").isEmpty())
        assertTrue(j.agentEvents("").isEmpty())
        assertTrue(j.agentEvents("unrelated").isEmpty())

        assertEquals(2,j.undoTurn(a.thread,next.turn))
        val reopened=DeviceJournal(DeviceFiles(j.files.ws))
        val history=reopened.agentEvents(a.thread)
        assertEquals(ids,history.map {it.id})
        assertTrue(history.all {it.undone && it.inverse==null && it.state=="applied"})
        assertTrue(reopened.turn(a.thread,next.turn).isEmpty())
        assertEquals("修订",reopened.images(revised).second!!.decodeToString())
        assertEquals(base,reopened.read())
        assertNull(reopened.read(other))
    }

    @Test fun independentEditsPreserveOwnersAfterRenameUndoAndReopen()=project {j->
        j.files.replace(path,null,base.toByteArray())
        assertEquals(base,j.read())
        assertEquals(0L,j.update(base,base,a))
        assertTrue(j.recent().isEmpty())
        val first=j.update(base,night,a)
        assertEquals(first,j.update(base,night,a))
        val shifted="intro\n"+night
        j.update(night,shifted,b)
        val final=shifted.replace("12","20")
        j.update(shifted,final,DeviceAuthor())
        val reopen=DeviceJournal(DeviceFiles(j.files.ws))
        assertEquals(3,reopen.recent().size)
        assertEquals(listOf(first),reopen.turn("first","one").map {it.id})
        assertEquals(a,reopen.turn("first","one").single().author)
        reopen.undo(first)
        assertEquals(final.replace("night","day"),j.read())
        assertEquals(listOf(b,null,null,null,DeviceAuthor()),j.blame(path).map {it.change?.author})
        assertTrue(j.turn("first","one").isEmpty())
        assertTrue(j.recent().last().undone)
        assertTrue(runCatching {j.undo(first)}.isFailure)
        val moved="home/另一个名字.txt"
        val rename=j.move(path,moved,checkNotNull(j.files.read(path)))
        assertNull(j.read())
        assertEquals("R",j.net().single().kind)
        assertEquals(path,j.net().single().previousPath)
        assertEquals(b,j.blame(moved).first().change?.author)
        j.undo(rename)
        assertNull(j.read(moved))
        assertEquals(b,j.blame(path).first().change?.author)
        assertEquals("M",j.net().single().kind)
    }

    @Test fun concurrentEditorsAcrossJournalInstancesPublishOnlyOneSuccess()=project {j->
        val pool=Executors.newFixedThreadPool(8)
        try {
            val start=CountDownLatch(1)
            val ready=CountDownLatch(8)
            val tasks=(0 until 8).map {i->
                pool.submit<Boolean>{
                    val handle=DeviceJournal(DeviceFiles(j.files.ws))
                    ready.countDown()
                    check(start.await(15,TimeUnit.SECONDS))
                    runCatching {handle.update(null,"winner $i",a.copy(call="parallel-$i"))}.isSuccess
                }
            }
            assertTrue(ready.await(15,TimeUnit.SECONDS))
            start.countDown()
            val published=tasks.map {it.get(30,TimeUnit.SECONDS)}
            assertEquals(1,published.count {it})
            assertEquals("winner "+published.indexOf(true),j.read())
            assertEquals(1,j.recent().size)
            assertArrayEquals(j.files.read(path),j.images(j.recent().single().id).second)
        }finally{pool.shutdownNow()}
    }

    @Test fun preflightBlocksPartialUndoAndRetryReversesSeveralWrites()=project {j->
        val other="home/其他.txt"
        j.update(null,"A",a)
        j.update(null,"B",a.copy(call="b"),other)
        j.update("B","C",a.copy(call="c"),other)
        j.files.replace(path,"A".toByteArray(),"external".toByteArray())
        assertEquals("conflict",j.status(j.recent().last()))
        assertTrue(runCatching {j.undoTurn(a.thread,a.turn)}.isFailure)
        assertEquals("C",j.read(other))
        assertEquals("external",j.read())
        assertNull(j.blame(path).single().change)
        assertEquals(3,j.recent().size)
        j.files.replace(path,"external".toByteArray(),"A".toByteArray())
        assertEquals(2,j.undoTurn(a.thread,a.turn))
        assertNull(j.read(other))
        assertNull(j.read())
        assertEquals(0,j.undoTurn(a.thread,a.turn))
        assertTrue(j.net().isEmpty())
    }

    @Test fun overlappingAndRevertedOverlapsNeverWriteConflictMarkers()=project {j->
        j.files.replace(path,null,base.toByteArray())
        val first=j.update(base,night,a)
        val red=night.replace("night","red")
        j.update(night,red,b)
        assertTrue(runCatching {j.undo(first)}.isFailure)
        assertEquals(red,j.read())
        j.update(red,night,DeviceAuthor())
        assertTrue(runCatching {j.undo(first)}.isFailure)
        assertEquals(night,j.read())
        assertEquals(3,j.recent().size)
    }

    @Test fun pendingWritesAreReconciledWithoutAttributingUnverifiedContent()=project {j->
        val store=DeviceJournalStore(j.files.ws)
        fun pending(name:String):Long=store.prepare(
            DeviceChange(0,name,a,"A",System.currentTimeMillis()),null,base.toByteArray())
        val skipped=pending(path)
        val recovered=pending("home/done.txt")
        val conflict=pending("home/other.txt")
        j.files.replace("home/done.txt",null,base.toByteArray())
        j.files.replace("home/other.txt",null,night.toByteArray())
        val reopen=DeviceJournal(j.files)
        repeat(2){reopen.recover()}
        assertEquals("aborted",store.record(skipped).info.state)
        assertEquals("recovered",store.record(recovered).info.state)
        assertEquals("conflict",store.record(conflict).info.state)
        assertTrue(reopen.net().isEmpty())
        assertTrue(reopen.turn(a.thread,a.turn).isEmpty())
        assertTrue(reopen.agentEvents(a.thread).isEmpty())
        assertEquals(night,reopen.read("home/other.txt"))
        assertTrue(runCatching {reopen.undo(conflict)}.isFailure)
        reopen.confirmRecovery(recovered)
        assertEquals(listOf(recovered),reopen.turn(a.thread,a.turn).map {it.id})
        assertEquals(listOf(recovered),reopen.agentEvents(a.thread).map {it.id})
        reopen.undo(recovered)
        assertNull(reopen.read("home/done.txt"))
    }

    @Test fun binaryHistoryExceedsCursorWindowAndDirectoriesMustStayEmpty()=project {j->
        val folder="home/文件夹"
        val nested="$folder/data.bin"
        val dir=j.mkdir(folder)
        val body=Random(19).nextBytes(2359296)
        val create=j.save(nested,null,body)
        assertTrue(runCatching {j.undo(dir)}.isFailure)
        assertTrue(runCatching {j.rmdir(folder)}.isFailure)
        assertArrayEquals(body,j.images(create).second)
        assertTrue(runCatching {j.blame(nested)}.isFailure)
        val delete=j.save(nested,body,null)
        assertEquals(listOf(dir),j.net().map {it.id})
        j.undo(delete)
        assertArrayEquals(body,j.files.read(nested))
        j.undo(create)
        j.undo(dir)
        assertTrue(j.net().isEmpty())
        assertFalse(File(j.files.ws.root,"文件夹").exists())
    }

    @Test fun privateHistoryAndSeparateSameNamedFilesNeverMix()=project {one->
        project {two->
            val id=one.update(null,"X",a)
            val other=two.update(null,"Y",a)
            assertEquals(1,two.turn(a.thread,a.turn).size)
            assertEquals(listOf(id),one.agentEvents(a.thread).map {it.id})
            assertEquals(listOf(other),two.agentEvents(a.thread).map {it.id})
            assertTrue(runCatching {two.images(id)}.isFailure)
            assertTrue(runCatching {two.undo(id)}.isFailure)
            assertEquals("applied",one.status(one.recent().single()))
            one.undo(id)
            assertEquals("Y",two.read())
        }
    }

    @Test fun staleClearAndStaleMoveDoNotTouchFilesOrHistory()=project {j->
        val target="home/second.txt"
        val head=j.update(null,base,a)
        j.update(base,night,b)
        assertTrue(runCatching {j.clearHistory(head)}.isFailure)
        assertEquals(2,j.recent().size)
        assertTrue(runCatching {j.move(path,target,base.toByteArray())}.isFailure)
        assertNull(j.read(target))
        assertEquals(night,j.read())
        assertTrue(runCatching {j.update(base,"stale editor",DeviceAuthor())}.isFailure)
        assertEquals(2L,j.clearHistory(j.recent().first().id))
        assertTrue(j.recent().isEmpty())
        assertTrue(runCatching {j.images(head)}.isFailure)
        assertEquals(night,j.read())
    }

    @Test fun netDiffIncludesPriorWritesButTurnDiffExcludesInterveningExternalEdits()=project {j->
        val first=j.update(null,"start\n",a)
        j.update("start\n","start\nnext\n",a.copy(call="second"))
        val record=j.net().single()
        assertEquals(first,record.baselineEvent)
        val diff=j.patch(WorkspaceDiffRequest(path,"项目变更",event=record.id,baselineEvent=record.baselineEvent))
        assertTrue(diff.contains("+start\n+next"))
        val other="other\nstart\nnext\n"
        j.files.replace(path,"start\nnext\n".toByteArray(),other.toByteArray())
        val last=j.update(other,other+"last\n",a.copy(call="third"))
        assertEquals(last,j.net().single().baselineEvent)
        assertEquals(TurnChange(path,3,0),j.summary(a.thread,a.turn).single())
        val turn=j.patch(WorkspaceDiffRequest(path,"本轮变更",chatThread=a.thread,chatTurn=a.turn))
        assertFalse(turn.contains("+other"))
        assertTrue(turn.contains("+last"))
    }

    @Test fun externalChangesRemainAnonymousAcrossSubsequentManualEdits()=project {j->
        val first="zero\r\none\r\ntwo\r\nthree"
        j.update(null,first,a)
        val external=first.replace("one","extern")
        j.files.replace(path,first.toByteArray(),external.toByteArray())
        val manual=external.replace("two","local")
        val change=j.update(external,manual,DeviceAuthor())
        val lines=j.blame(path)
        assertEquals(listOf(a,null,DeviceAuthor(),a),lines.map {it.change?.author})
        assertEquals(listOf("zero","extern","local","three"),lines.map {it.text})
        j.undo(change)
        assertEquals(external,j.read())
        assertEquals(listOf(a,null,a,a),j.blame(path).map {it.change?.author})
        assertTrue(runCatching {j.undo(j.recent().last().id)}.isFailure)
    }

    @Test fun sharedVolumeBlocksCrossProjectAbaEvenWhenBytesMatch(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("probeShared")=="yes" &&
            android.os.Build.VERSION.SDK_INT>=30 && Environment.isExternalStorageManager())
        project {one->project {two->
            val folder="primary/Documents/AIDE-journal-"+UUID.randomUUID()
            val file="$folder/same.txt"
            one.mkdir(folder)
            try {
                val id=one.update(null,night,a,file)
                two.update(night,base,b,file)
                two.update(base,night,DeviceAuthor(),file)
                assertEquals("conflict",one.status(one.recent().first()))
                assertTrue(runCatching {one.undo(id)}.isFailure)
                assertEquals(night,two.read(file))
                assertTrue(runCatching {two.images(id)}.isFailure)
            }finally{
                one.files.read(file)?.let {current->
                    if(current.decodeToString() in listOf(base,night))one.files.replace(file,current,null)
                }
                one.rmdir(folder)
            }
        }}
    }
}
