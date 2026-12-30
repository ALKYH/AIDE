package com.alky.aide

import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class DeviceTurnTest {
    private val action=DeviceAuthor("chat","turn","call","write_file")
    private fun project(test:(DeviceJournal)->Unit){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val folder=privateProjectDir(context,id)
        check(folder.resolve("workspace").mkdirs()) // Never touch the user's configured workspace base.
        check(context.getSharedPreferences(projectPrefs(id),0).edit().putString("projectType",deviceType).commit())
        val journal=DeviceJournal(DeviceFiles(Workspace(context,id)))
        try {test(journal)} finally {
            journal.clearHistory()
            folder.deleteRecursively()
            File(context.cacheDir,"builds/$id").deleteRecursively()
            File(context.filesDir,"releases/$id").deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(context).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    @Test fun pythonUsesTheSameGlobalDirectoryJournalAndUndo()=project {j->
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("filesystem")=="yes")
        val ws=j.files.ws
        val path="home/input.txt"
        j.files.replace(path,null,"original".toByteArray())
        val engine=AgentPython(ws.context,ws.projectId)
        val author=action.copy(tool=pythonTool)
        val access=PythonWorkspace(ws,device=DeviceTurn(j,"home",emptyList()),author=author){_,_,_->true}
        kotlinx.coroutines.runBlocking {
            access.run(engine,"value=open('input.txt').read()\nwith open('output.txt','w') as f: f.write(value+' copy')")
            assertEquals("original copy",j.text("home/output.txt"))
            assertEquals(author,j.turn(author.thread,author.turn).single().author)
            assertEquals(1,j.undoTurn(author.thread,author.turn))
            assertNull(j.files.read("home/output.txt"))
            val narrow=PythonWorkspace(ws,references=listOf(path),device=DeviceTurn(j,"",listOf(path)),author=author){_,_,_->true}
            assertTrue(narrow.run(engine,"print(open('home/input.txt').read())").contains("original"))
            assertTrue(runCatching {narrow.run(engine,"open('home/other.txt','w').write('x')")}.isFailure)
            assertNull(j.files.read("home/other.txt"))
        }
    }

    @Test fun fileSetHasNoImplicitSiblingsOrParent()=project {j->
        val allowed="home/one/notes.txt"
        val secret="home/one/other.txt"
        val second="home/two/notes.txt"
        j.files.local(allowed)?.parentFile?.mkdirs()
        j.files.local(second)?.parentFile?.mkdirs()
        for(name in listOf(allowed,secret,second))j.files.replace(name,null,"match".toByteArray())
        val turn=DeviceTurn(j,"",listOf(allowed,second))
        assertEquals(listOf(allowed,second),turn.names())
        assertEquals(setOf(allowed,second),turn.search("match").map {it.path}.toSet())
        assertFalse(turn.allows(secret))
        assertTrue(runCatching {turn.write(secret,"match","bad",action)}.isFailure)
        assertEquals("match",j.text(secret))
        assertTrue(j.recent().isEmpty())
    }

    @Test fun dashboardAndVolumesHaveNoImplicitFileScope()=project {j->
        val hidden="home/隐藏.txt"
        j.files.replace(hidden,null,"秘密".toByteArray())
        for(location in listOf("","primary","volume-1234-ABCD")){
            val turn=DeviceTurn(j,location,emptyList())
            assertEquals("",turn.base)
            assertTrue(turn.names().isEmpty())
            assertTrue(turn.search("秘密").isEmpty())
            assertEquals("",turn.inspect("list_files",JSONObject(),false))
            val args=JSONObject().put("path","隐藏.txt")
            turn.qualify("write_file",args)
            assertFalse(turn.allows(args.getString("path")))
            for(path in listOf(hidden,"primary/隐藏.txt","/隐藏.txt","attachment/隐藏.txt")){
                assertFalse(turn.allows(path))
                assertTrue(runCatching {turn.inspect("read_file",JSONObject().put("path",path),false)}.isFailure)
                assertTrue(runCatching {turn.write(path,null,"覆盖",action)}.isFailure)
            }
            assertTrue(runCatching {j.importGitHubText(location,"新建.txt","未导入")}.isFailure)
        }
        assertEquals("秘密",j.text(hidden))
        assertTrue(j.recent().isEmpty())
    }

    @Test fun folderAttachmentIsTurnLocalReadOnlyAndIsolatedFromEditor()=project {j->
        val ws=j.files.ws
        val context=ws.context
        val provider=DeviceFilesTest.FixtureProvider(ws.root)
        val authority=context.packageName+".fixture."+UUID.randomUUID()
        provider.attachInfo(context,ProviderInfo().apply {
            this.authority=authority
            exported=true
            grantUriPermissions=true
            readPermission=android.Manifest.permission.MANAGE_DOCUMENTS
            writePermission=android.Manifest.permission.MANAGE_DOCUMENTS
        })
        val resolver=ContentResolver.wrap(provider)
        val wrapped=object:ContextWrapper(context){
            override fun getContentResolver()=resolver
        }
        val journal=DeviceJournal(DeviceFiles(Workspace(wrapped,ws.projectId)))
        val uri=DocumentsContract.buildTreeDocumentUri(authority,"opaque:root")
        val setup=DeviceFilesTree(resolver,uri,"fixture",true)
        setup.replace("fixture/笔记.md",null,"开头\n关键字".toByteArray())
        setup.mkdir("fixture/子目录")
        setup.replace("fixture/子目录/资料.md",null,"资料".toByteArray())
        val folder=DeviceChatFolder.inspect(resolver,uri)
        assertEquals("fixture",folder.name)
        val turn=DeviceTurn(journal,"home",listOf("home/旧引用.txt"),folder)
        val path="attachment/笔记.md"
        assertEquals("attachment",turn.base)
        assertEquals(path,turn.inspect("list_files",JSONObject(),false))
        assertEquals("笔记.md",turn.inspect("list_files",JSONObject(),true))
        assertEquals(1,turn.search("关键字").size)
        val args=JSONObject().put("path","笔记.md")
        turn.qualify("read_file",args)
        assertEquals(path,args.getString("path"))
        assertEquals("开头\n关键字",turn.inspect("read_file",args,false))
        assertEquals("2  关键字",turn.inspect("read_lines",args.put("start",2).put("count",1),false))
        val nested=JSONObject().put("path","子目录/资料.md")
        turn.qualify("read_file",nested)
        assertEquals("资料",turn.inspect("read_file",nested,false))
        for(denied in listOf("home/旧引用.txt","primary/a.txt","attachment/../a.txt","attachment/.git/config",
            "attachment//bad","attachment/子目录/../../a","attachmentX/笔记.md","/etc/hosts")){
            assertFalse(denied,turn.allows(denied))
            assertTrue(runCatching {turn.inspect("read_file",JSONObject().put("path",denied),false)}.isFailure)
        }
        assertTrue(runCatching {turn.before(path)}.isFailure)
        assertTrue(runCatching {turn.write(path,"开头\n关键字","覆盖",action)}.isFailure)
        assertTrue(runCatching {turn.media("create_document",args,action)}.isFailure)
        assertTrue(runCatching {turn.inspect("git_status",JSONObject(),false)}.isFailure)
        assertEquals("开头\n关键字",setup.read("fixture/笔记.md")?.deviceText())
        assertFalse(DeviceTurn(journal,"",emptyList()).allows(path))
        assertTrue(j.recent().isEmpty())
    }

    @Test fun pinnedDirectoryAndExactReferencesDoNotGrantSiblingAccess()=project {j->
        val root="home/资料"
        val other="home/资料集"
        val ref="$other/引用.md"
        val hidden="$other/其他.md"
        j.files.mkdir(root)
        j.files.mkdir(other)
        j.files.replace(ref,null,"引用".toByteArray())
        j.files.replace(hidden,null,"同名关键字".toByteArray())
        val refs=mutableListOf(ref)
        val turn=DeviceTurn(j,root,refs)
        refs+=hidden
        j.files.ws.preferences.edit().putString("deviceDirectory",other).commit()
        val args=JSONObject().put("path","笔记.md")
        turn.qualify("write_file",args)
        val path=args.getString("path")
        assertEquals("$root/笔记.md",path)
        turn.write(path,turn.before(path),"同名关键字",action)
        assertEquals(listOf(path),turn.names())
        assertEquals(1,turn.search("关键字").size)
        assertTrue(turn.allows(ref))
        turn.write(ref,turn.before(ref),"引用已更新",action.copy(call="ref"))
        assertEquals("引用已更新",j.text(ref))
        for(denied in listOf(hidden,"$root/../资料集/其他.md","$root/.git/config","/etc/hosts","$root/a\\b")){
            assertFalse(denied,turn.allows(denied))
            assertTrue(runCatching {turn.before(denied)}.isFailure)
            assertTrue(runCatching {turn.write(denied,null,"拒绝",action)}.isFailure)
        }
        assertEquals("同名关键字",j.text(hidden))
        assertEquals(2,j.turn(action.thread,action.turn).size)
    }

    @Test fun missingTreeDoesNotRedirectPendingEditsToProjectHome()=project {j->
        val vanished="tree-"+UUID.randomUUID()
        val attempt=runCatching {
            val turn=DeviceTurn(j,"$vanished/旧目录",emptyList())
            val args=JSONObject().put("path","草稿.txt")
            turn.qualify("write_file",args)
            val path=args.getString("path")
            turn.write(path,turn.before(path),"不可写",action)
        }
        assertTrue(attempt.isFailure)
        assertNull(j.files.read("home/草稿.txt"))
        assertTrue(j.recent().isEmpty())
    }

    @Test fun externalChangesBeforeAndDuringApprovalRequireReread()=project {j->
        val path="home/数据.md"
        val turn=DeviceTurn(j,"home",emptyList())
        val args=JSONObject().put("path",path)
        j.files.replace(path,null,"初始".toByteArray())
        assertEquals("初始",turn.inspect("read_file",args,false))
        j.files.replace(path,"初始".toByteArray(),"新内容".toByteArray())
        assertTrue(runCatching {turn.before(path)}.isFailure)
        assertEquals("新内容",turn.inspect("read_file",args,false))
        val expected=turn.before(path)
        j.files.replace(path,"新内容".toByteArray(),"编辑中".toByteArray())
        assertTrue(runCatching {turn.write(path,expected,"过期",action)}.isFailure)
        assertEquals("编辑中",j.text(path))
        assertTrue(j.recent().isEmpty())
        turn.inspect("read_file",args,false)
        turn.write(path,turn.before(path),"合并",action.copy(call="retry"))
        assertEquals("合并",turn.before(path))
        assertEquals(1,j.recent().size)
    }

    @Test fun draftCompareAndSetPreservesNewerEditAndNeverPublishes()=project {j->
        val store=DeviceDraftStore(j.files.ws)
        val other=DeviceDraftStore(j.files.ws)
        val draft=DeviceDraft("home/草稿.txt","旧版本","草稿",true)
        val newer=draft.copy(text="另一个窗口的修改")
        try{
            store.retain(null,draft)
            assertEquals(draft,other.load())
            other.retain(draft,newer)
            assertTrue(runCatching {store.retain(draft,draft.copy(text="过期覆盖"))}.isFailure)
            store.discard(draft)
            assertEquals(newer,other.load())
            assertNull(j.files.read(draft.path))
            assertTrue(j.recent().isEmpty())
        }finally{store.discard(store.load())}
    }

    @Test fun repositoryImportCannotEscapeOrReplaceAnExistingDocument()=project {j->
        for(name in listOf("../文件.txt","x/y","/data",".git")){
            assertTrue(runCatching {j.importGitHubText("home",name,"未导入")}.isFailure)
        }
        assertTrue(runCatching {j.importGitHubText("home/已移除","资料.txt","未导入")}.isFailure)
        val path=j.importGitHubText("home","资料.txt","保留")
        assertEquals("home/资料.txt",path)
        assertTrue(runCatching {j.importGitHubText("home","资料.txt","重复")}.isFailure)
        assertEquals("保留",j.text(path))
        j.undo(j.net().single().id)
        assertNull(j.files.read(path))
    }

    @Test fun generatedDocumentIsVerifiedAttributedAndUndoableAfterReopen()=project {j->
        val turn=DeviceTurn(j,"home",emptyList())
        val author=action.copy(tool="create_document")
        val args=JSONObject().put("path","任务.docx").put("content","# 测试\n文档正文")
        turn.qualify(author.tool,args)
        val path="home/任务.docx"
        assertEquals(path,args.getString("path"))
        assertTrue(turn.media(author.tool,args,author).contains(path))
        assertTrue(turn.media("inspect_asset",args,author).contains("文档正文"))
        assertTrue(runCatching {turn.media(author.tool,args,author.copy(call="again"))}.isFailure)
        val reopened=DeviceJournal(DeviceFiles(Workspace(j.files.ws.context,j.files.ws.projectId)))
        val created=reopened.turn(author.thread,author.turn).single()
        assertEquals(author,created.author)
        assertArrayEquals(j.files.read(path),reopened.images(created.id).second)
        assertTrue(turn.inspect("git_status",JSONObject(),false).contains(path))
        assertEquals(1,reopened.undoTurn(author.thread,author.turn))
        assertNull(j.files.read(path))
        assertFalse(turn.inspect("git_status",JSONObject(),false).contains(path))
        assertTrue(reopened.net().isEmpty())
    }
}
