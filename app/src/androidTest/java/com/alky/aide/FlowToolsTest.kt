package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FlowToolsTest {
    private fun project(type:String="general",test:suspend (Workspace,FlowTools,TurnSnapshots)->Unit)=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val storage=WorkspaceStorage.prefs(context)
        val folder=privateProjectDir(context,id)
        val root=File(folder,"workspace")
        check(root.mkdirs())
        try {
            check(storage.edit().putString("root.$id",root.path).commit())
            check(context.getSharedPreferences(projectPrefs(id),0).edit().putString("projectType",type).commit())
            val ws=Workspace(context,id)
            val tools=FlowTools(ws,UUID.randomUUID().toString(),UUID.randomUUID().toString(),type=="hello")
            val snapshots=TurnSnapshots(File(folder,"chat-snapshots.git"),ws::file)
            snapshots.begin(tools.thread,tools.turn)
            test(ws,tools,snapshots)
        }finally{
            folder.deleteRecursively()
            File(context.filesDir,"releases/$id").deleteRecursively()
            File(context.cacheDir,"builds/$id").deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            storage.edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    private fun path(name:String)=JSONObject().put("path",name)
    private fun edit(name:String,content:String)=path(name).put("content",content)
    private val yes:suspend (JSONObject,String)->Boolean={_,_->true}

    @Test fun editsUseReviewAndCanBeUndoneTogether()=project {ws,tools,snapshots->
        ws.write("notes.md","one\ntwo")
        assertEquals("2  two",tools.execute("read_lines",path("notes.md").put("start",2).put("count",1),yes))
        val patch=path("notes.md").put("before","two").put("after","three").put("line",0).put("column",0)
        tools.execute("replace_at",patch){_,diff->"− two" in diff && "+ three" in diff}
        tools.execute("write_file",edit("progress.md","ok"),yes)
        assertEquals("one\nthree",tools.execute("read_file",path("notes.md"),yes))
        assertEquals(listOf("notes.md","progress.md"),snapshots.changes(tools.thread,tools.turn).map {it.path})
        assertEquals(2,snapshots.undo(tools.thread,tools.turn))
        assertEquals("one\ntwo",ws.readSource("notes.md"))
        assertFalse(ws.file("progress.md").exists())
        assertFalse(ws.isRepository)
    }

    @Test fun staleReadsConcurrentChangesAndDenialsNeverOverwrite()=project {ws,tools,snapshots->
        val file="notes.md"
        val change=edit(file,"agent")
        ws.write(file,"v1")
        tools.execute("read_file",path(file),yes)
        ws.write(file,"v2")
        assertTrue(runCatching {tools.execute("write_file",change,yes)}.isFailure)
        assertEquals("v2",tools.execute("read_file",path(file),yes))
        assertTrue(runCatching {tools.execute("write_file",change){_,_->ws.write(file,"v3");true}}.isFailure)
        assertEquals("v3",tools.execute("read_file",path(file),yes))
        assertTrue(runCatching {tools.execute("write_file",change){_,_->false}}.isFailure)
        assertTrue(runCatching {tools.execute("write_file",edit("../other","bad"),yes)}.isFailure)
        assertEquals("v3",ws.readSource(file))
        assertTrue(snapshots.changes(tools.thread,tools.turn).isEmpty())
    }

    @Test fun helloCanOnlyCreateReports()=project("hello"){ws,tools,_->
        assertEquals(helloTools,tools.supported)
        assertTrue(runCatching {tools.execute("write_file",edit("tasks.md","bad"),yes)}.isFailure)
        tools.execute("write_file",edit("report.md","first"),yes)
        assertTrue(runCatching {tools.execute("write_file",edit("report.md","second"),yes)}.isFailure)
        assertEquals("first",ws.readSource("report.md"))
    }

    @Test fun detachedGlobalDoesNotInheritProjectOrTerminalAccess()=project(deviceType){ws,tools,_->
        assertTrue(tools.supported.all {it==pythonTool || it in pythonActions})
        assertTrue(runCatching {tools.execute("write_file",edit("notes.md","bad"),yes)}.isFailure)
        assertFalse(ws.file("notes.md").exists())
    }

    @Test fun publicationRechecksCatalogAndDoesNotExecute()=project {ws,tools,_->
        val args=JSONObject().put("spec",publishSchemeDescription.substringAfter("e.g. ").substringBefore(". Use a new"))
        val proposal=schemeProposal(args,null)
        assertTrue(runCatching {
            tools.execute(publishSchemeTool,args){_,_->
                ws.preferences.edit().putString("scheme.catalog","[ ]").commit()
            }
        }.isFailure)
        assertEquals("[ ]",ws.preferences.getString("scheme.catalog",null))
        val retry=FlowTools(ws,tools.thread,UUID.randomUUID().toString())
        retry.execute(publishSchemeTool,args){_,preview->proposal.id in preview && "npm" in preview}
        assertEquals(proposal.id,ws.preferences.getString("scheme.selection",null))
        assertTrue(proposal.name in retry.execute("inspect_release",JSONObject(),yes))
        assertFalse(ws.preferences.contains("scheme.job"))
        assertTrue(runCatching {retry.execute(publishSchemeTool,args,yes)}.isFailure)
    }

    @Test fun deniedBuildDoesNotCreateArtifacts()=project {ws,tools,_->
        assertTrue("build_apk" in tools.supported)
        var reviewed=false
        assertTrue(runCatching {
            tools.execute("build_apk",JSONObject()){_,details->reviewed=details.isNotBlank();false}
        }.isFailure)
        assertTrue(reviewed)
        assertFalse(ws.artifact.exists())
        assertFalse(ws.readyToInstall)
    }
}
