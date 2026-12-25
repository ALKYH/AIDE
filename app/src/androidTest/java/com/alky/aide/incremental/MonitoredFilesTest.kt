package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Real shared storage with independent workspace and journal instances. */
class MonitoredFilesTest {
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val agent=DeviceAuthor("thread-a","turn-one","write","write_file")

    private fun project(test:(DeviceJournal,String)->Unit)=withDeviceDownloadsProbe("probeShared"){base,_->
        val id=UUID.randomUUID().toString()
        val prefs=ctx.getSharedPreferences(projectPrefs(id),0)
        check(prefs.edit().putString("projectType",deviceType).commit())
        val ws=Workspace(ctx,id)
        val journal=DeviceJournal(DeviceFiles(ws))
        try {test(journal,base)} finally {
            journal.clearHistory()
            ws.root.deleteRecursively()
            privateProjectDir(ctx,id).deleteRecursively()
            File(ctx.cacheDir,"builds/$id").deleteRecursively()
            File(ctx.filesDir,"releases/$id").deleteRecursively()
            ctx.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(ctx).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    private fun DeviceJournal.reopen()=DeviceJournal(DeviceFiles(Workspace(ctx,files.ws.projectId)))
    private fun DeviceJournal.write(path:String,before:String?,after:String,author:DeviceAuthor=DeviceAuthor())=
        save(path,before?.toByteArray(),after.toByteArray(),author)

    @Test fun onlyAnActualUndoRestoresMembershipAfterDeletion()=project {j,base->
        val path="$base/已监控.md"
        val data="draft".toByteArray()
        j.files.replace(path,null,data)
        val monitor=MonitoredFiles(j)
        monitor.add(listOf(path))
        val deletion=j.save(path,data,null)
        assertTrue(monitor.paths().isEmpty())
        j.undo(deletion)
        assertEquals(listOf(path),MonitoredFiles(j.reopen()).paths())
        j.save(path,data,null)
        j.save(path,null,data)
        assertTrue(monitor.paths().isEmpty())
    }

    @Test fun explicitSelectionDoesNotWriteOrWatchUnrelatedEdits()=project {j,base->
        val target="$base/手动选择.txt"
        val other="$base/其他.txt"
        j.files.replace(target,null,"原文".toByteArray())
        val monitor=MonitoredFiles(j)
        val reopened=MonitoredFiles(j.reopen())
        assertTrue(runCatching {monitor.add(listOf(target,target,base,"$base/不存在.txt","home/私有.txt"))}.isFailure)
        assertTrue(monitor.paths().isEmpty())
        monitor.add(listOf(target,target))
        assertEquals(listOf(target),reopened.paths())
        assertTrue(j.recent().isEmpty())
        assertTrue(j.net().isEmpty())
        assertEquals("原文",j.text(target))

        j.write(other,null,"手动编辑")
        j.write(other,"手动编辑","采纳建议",DeviceAuthor(thread=agent.thread,tool="采纳助手建议"))
        val timeline=ChatTimeline(j.files.ws.preferences)
        timeline.openTurn(0,agent.turn)
        val call=timeline.startCall("write_file",JSONObject().put("path",other),agent.turn)
        timeline.finishCall(call,"failed","用户已拒绝")
        assertTrue(runCatching {j.write(other,"过期内容","冲突提议",agent)}.isFailure)
        assertEquals(0L,j.write(other,"采纳建议","采纳建议",agent))
        assertEquals(listOf(target),monitor.paths())
        assertEquals(2,j.recent().size)
        assertEquals("采纳建议",j.text(other))
        reopened.remove(target)
        assertTrue(monitor.paths().isEmpty())
        assertEquals("原文",j.text(target))
    }

    @Test fun appliedWritesAccumulateAcrossTurnsButRemovedPathsNeedANewWrite()=project {j,base->
        val first="$base/清单.txt"
        val second="$base/说明.txt"
        val third="$base/日程.txt"
        val monitor=MonitoredFiles(j)
        val other=j.reopen()
        val id=j.write(first,null,"1",agent)
        other.write(second,null,"2",agent.copy(turn="turn-two"))
        j.write(third,null,"3",agent.copy(thread="thread-b"))
        assertEquals(listOf(third,second,first),MonitoredFiles(j.reopen()).paths())
        monitor.remove(first)
        // Replaying an acknowledged call must not recreate a removed entry.
        assertEquals(id,other.write(first,null,"1",agent))
        other.write(first,"1","手动")
        assertEquals(listOf(third,second),MonitoredFiles(other).paths())
        j.write(first,"手动","新操作",agent.copy(turn="turn-three"))
        assertEquals(listOf(first,third,second),monitor.paths())
        assertEquals(5,j.recent().size)
    }

    @Test fun renameAndUndoFollowTheSameFileAndRespectExplicitSelections()=project {j,base->
        val explicit="$base/自选.txt"
        val moved="$base/已重命名.txt"
        val automatic="$base/自动.txt"
        val monitor=MonitoredFiles(j)
        for(path in listOf(explicit,automatic))j.files.replace(path,null,"开始".toByteArray())
        monitor.add(listOf(explicit))
        val rename=j.move(explicit,moved,"开始".toByteArray())
        assertEquals(listOf(moved),MonitoredFiles(j.reopen()).paths())
        j.undo(rename)
        assertEquals(listOf(explicit),monitor.paths())
        j.write(explicit,"开始","已修改",agent)
        j.write(automatic,"开始","已修改",agent.copy(call="write-two"))
        assertEquals(listOf(automatic,explicit),monitor.paths())
        assertEquals(2,j.undoTurn(agent.thread,agent.turn))
        assertEquals(listOf(explicit),MonitoredFiles(j.reopen()).paths())
        assertEquals("开始",j.text(automatic))
        assertEquals("开始",j.text(explicit))
        assertTrue(j.net().isEmpty())
    }

    @Test fun clearSkipsUnreadEventsAndLeavesUndoAndFilesIntact()=project {j,base->
        val first="$base/甲.txt"
        val second="$base/乙.txt"
        val monitor=MonitoredFiles(j)
        val initial=j.write(first,null,"甲",agent)
        assertEquals(listOf(first),monitor.paths())
        val other=j.reopen()
        val unread=other.write(second,null,"乙",agent.copy(turn="turn-two"))
        MonitoredFiles(other).clear()
        assertTrue(monitor.paths().isEmpty())
        assertTrue(MonitoredFiles(j.reopen()).paths().isEmpty())
        assertEquals(listOf(unread,initial),j.recent().map {it.id})
        assertEquals("甲",j.text(first))
        assertEquals("乙",j.text(second))
        other.undo(unread)
        assertNull(j.files.read(second))
        assertTrue(monitor.paths().isEmpty())
        j.write(first,"甲","甲改",agent.copy(turn="turn-three"))
        assertEquals(listOf(first),MonitoredFiles(other).paths())
    }

    @Test fun interruptedPublicationOnlyAppearsAfterConfirmationEvenPastTheCursor()=project {j,base->
        val pending="$base/中断.txt"
        val later="$base/后续.txt"
        val body="待确认".toByteArray()
        val id=DeviceJournalStore(j.files.ws).prepare(
            DeviceChange(0,pending,agent,"A",System.currentTimeMillis()),null,body)
        val monitor=MonitoredFiles(j)
        assertTrue(monitor.paths().isEmpty())
        j.files.replace(pending,null,body)
        j.recover()
        j.write(later,null,"已确认",agent.copy(turn="turn-two"))
        assertEquals(listOf(later),MonitoredFiles(j.reopen()).paths())
        j.confirmRecovery(id)
        assertEquals(listOf(pending,later),monitor.paths())
        monitor.remove(pending)
        assertEquals(listOf(later),MonitoredFiles(j.reopen()).paths())
    }
}
