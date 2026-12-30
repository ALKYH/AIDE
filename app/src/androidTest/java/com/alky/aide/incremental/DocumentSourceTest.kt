package com.alky.aide

import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class DocumentSourceTest {
    private fun project(block:(Workspace)->Unit){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val folder=privateProjectDir(context,id)
        val root=File(folder,"workspace")
        check(root.mkdirs())
        val store=WorkspaceStorage.prefs(context)
        try{
            check(store.edit().putString("root.$id",root.path).commit())
            context.getSharedPreferences(projectPrefs(id),0).edit().putString("projectType",deviceType).commit()
            block(Workspace(context,id))
        }finally{
            context.deleteSharedPreferences(projectPrefs(id))
            store.edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
            folder.deleteRecursively()
        }
    }

    @Test fun exactGrantDoesNotReadContentsOrExposeNamesInParent()=project {ws->
        val files=DeviceFiles(ws)
        val chosen="home/资料/sample.bin"
        val sibling="home/资料/untouched.txt"
        val file=checkNotNull(files.local(chosen))
        file.parentFile!!.mkdirs()
        // A metadata request must succeed even though reading this file is prohibited.
        RandomAccessFile(file,"rw").use {it.setLength(deviceFileLimit+1L)}
        checkNotNull(files.local(sibling)).writeText("private")
        val turn=DeviceTurn(DeviceJournal(files),"",listOf(chosen))
        val session=WorkspaceFiles(ws,turn)
        assertEquals("home",session.list("").single().path)
        assertEquals("home/资料",session.list("home").single().path)
        assertEquals(chosen,session.list("home/资料").single().path)
        assertEquals(deviceFileLimit+1L,checkNotNull(session.stat(chosen)).size)
        assertNull(session.stat(sibling))
        assertTrue(runCatching {session.read(sibling)}.isFailure)
        assertTrue(runCatching {session.read(chosen)}.isFailure)
        file.writeText("updated")
        assertEquals(7L,session.list("home/资料").single().size)
        file.writeText("now")
        assertEquals("now",session.text(chosen))
        assertTrue(runCatching {session.list("primary")}.isFailure)
        assertTrue(runCatching {session.stat("home/../资料")}.isFailure)
    }

    @Test fun groupRollbackSimulatesChildrenButDoesNotTouchForeignOrHiddenEntries()=project {ws->
        val files=DeviceFiles(ws)
        val j=DeviceJournal(files)
        val path="home/report/summary/result.txt"
        val payload="draft".toByteArray()
        val dir=DeviceAuthor("thread","make","base",pythonTool)
        val write=dir.copy(turn="write",call="save")
        try{
            j.mkdir("home/report",dir)
            j.mkdir("home/report/summary",dir)
            j.save(path,null,payload,write)
            assertTrue(runCatching {j.undoGroup(dir.thread,listOf(dir.turn,write.turn),dir.call)}.isFailure)
            val hidden=File(ws.root,"report/.aide-publish-unrelated").apply {writeText("outside")}
            assertTrue(runCatching {j.undoGroup(dir.thread,listOf(dir.turn,write.turn))}.isFailure)
            assertArrayEquals(payload,files.read(path))
            assertEquals("outside",hidden.readText())
            assertTrue(hidden.delete())
            assertEquals(3,j.undoGroup(dir.thread,listOf(dir.turn,write.turn)))
            assertNull(files.stat("home/report"))
        }finally{j.clearHistory()}
    }

    @Test fun undoDeletionRecreatesMissingAncestorsBeforeChildren()=project {ws->
        val files=DeviceFiles(ws)
        val j=DeviceJournal(files)
        val path="home/report/summary/result.txt"
        val payload="draft".toByteArray()
        val owner=DeviceAuthor("thread","delete","call",pythonTool)
        try{
            files.mkdir("home/report")
            files.mkdir("home/report/summary")
            files.replace(path,null,payload)
            j.save(path,payload,null,owner)
            j.rmdir("home/report/summary",owner)
            j.rmdir("home/report",owner)
            assertEquals(3,j.undoTurn(owner.thread,owner.turn))
            assertArrayEquals(payload,files.read(path))
        }finally{j.clearHistory()}
    }

    @Test fun failedPublishUsesExactJournalIdsAndPreservesOtherCalls()=project {ws->
        val files=DeviceFiles(ws)
        val journal=DeviceJournal(files)
        val author=DeviceAuthor("thread","turn","call",pythonTool)
        val path="home/shared.txt"
        val payload="keep".toByteArray()
        val root=DeviceTurn(journal,"home",emptyList())
        try{
            val previous=journal.save(path,null,payload,author.copy(call="earlier"))
            kotlinx.coroutines.runBlocking {
                val bridge=PythonFileBridge(WorkspaceFiles(ws,root,author),ws,root,true,emptyMap(),true,true,
                    {},{_,_->},{_,_,_->true},kotlinx.coroutines.Dispatchers.IO,{"home/$it"})
                assertArrayEquals(payload,bridge.source(path))
                bridge.handle(6,"/work/temp",byteArrayOf())
                bridge.propose(path,"update".toByteArray())
                bridge.propose("home/temp/result.txt","result".toByteArray())
                // Preflight sees no competing file. Publication then fails
                // when its missing parent cannot be pinned.
                bridge.propose("home/missing/other.txt","abort".toByteArray())
                assertTrue(runCatching {bridge.publish("ok")}.isFailure)
            }
            assertArrayEquals(payload,root.pythonBytes(path))
            assertNull(files.stat("home/temp"))
            assertEquals(listOf(previous),journal.turn(author.thread,author.turn).map {it.id})
            assertEquals(3,journal.recent().count {it.author==author && it.undone})
        }finally{journal.clearHistory()}
    }

    @Test fun safResolutionStaysOnTheSelectedTreeAndCannotWrite()=project {ws->
        val context=ws.context
        val provider=DeviceFilesTest.FixtureProvider(ws.root)
        val authority=context.packageName+".documents."+UUID.randomUUID()
        provider.attachInfo(context,ProviderInfo().apply {
            this.authority=authority;exported=true;grantUriPermissions=true
            readPermission=android.Manifest.permission.MANAGE_DOCUMENTS
            writePermission=android.Manifest.permission.MANAGE_DOCUMENTS
        })
        val resolver=ContentResolver.wrap(provider)
        val tree=DocumentsContract.buildTreeDocumentUri(authority,"opaque:root")
        val setup=DeviceFilesTree(resolver,tree,"fixture",true)
        setup.mkdir("fixture/folder")
        setup.replace("fixture/folder/data.txt",null,"test".toByteArray())
        val wrapped=object:ContextWrapper(context){ override fun getContentResolver()=resolver }
        val files=DeviceFiles(Workspace(wrapped,ws.projectId))
        val turn=DeviceTurn(DeviceJournal(files),"home",listOf("home/other"),DeviceChatFolder.inspect(resolver,tree))
        val session=WorkspaceFiles(ws,turn,DeviceAuthor("first","turn"))
        val path="attachment/folder/data.txt"
        assertTrue(checkNotNull(session.stat("attachment/folder")).directory)
        assertEquals(session.list("attachment/folder").single(),session.stat(path))
        assertEquals("test",session.text(path))
        assertNull(session.stat("home/other"))
        assertTrue(runCatching {session.commitText(path,"test","changed")}.isFailure)
        assertTrue(runCatching {session.mkdir("attachment/other")}.isFailure)
        assertEquals("test",session.text(path))
    }
}
