package com.alky.aide

import com.alky.aide.engine.FileScope
import com.alky.aide.engine.TaskStage
import com.alky.aide.engine.WorkflowParser

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.io.File
import java.nio.file.Files

class ExecutionKernelTest {
    @Test fun requestsCannotReopenATerminalAction(){
        for(state in TaskStage.entries){
            if(state.terminal)assertTrue(TaskStage.entries.none {state.canMoveTo(it)})
            else assertTrue(state.canMoveTo(TaskStage.Cancelled))
        }
        assertFalse(TaskStage.Queued.canMoveTo(TaskStage.WaitingInput))
        assertTrue(TaskStage.Running.canMoveTo(TaskStage.Paused))
        assertTrue(TaskStage.Paused.canMoveTo(TaskStage.Running))
    }
    @Test fun filesystemScopeDoesNotCrossBoundaries(){
        listOf("","a//b","/data","a/..","a/./b","a/.GIT/x","a\\b").forEach {path->
            assertThrows(IllegalArgumentException::class.java){FileScope.validate(path)}
        }
        FileScope.validate("笔记/2026 年.md")
        assertTrue(FileScope.inside("home/a","home/a/file"))
        assertFalse(FileScope.inside("home/a","home/another"))
    }
    @Test fun schemasAreIndependentAcrossEngines(){
        val names=setOf("write_file",pythonTool,"unknown",createFlowTool)
        val first=ToolRegistry.schema(names)
        assertEquals(3,first.length())
        val initial=first.toString()
        first.getJSONObject(0).getJSONObject("function").put("name","mutated")
        assertEquals(initial,agentToolDefinitions(names).toString())
        assertTrue(ToolRegistry.catalog.values.all {it.description.isNotBlank()})
    }
    @Test fun groupUndoChecksAllTargetsBeforeUndoAndUsesPerCallImages(){
        val root=Files.createTempDirectory("task-ledger").toFile()
        fun id()=UUID.randomUUID().toString()
        try{
            val store=TurnSnapshots(File(root,"snapshots.git"),root::resolve)
            val t1=id()
            val t2=id()
            val a=File(root,"a")
            val b=File(root,"b")
            val raw=byteArrayOf(0,55,-1)
            a.writeBytes(raw)
            store.begin("first",t1)
            store.writeBytes("first",t1,"a",raw,"one".toByteArray(),"c1"){a.writeText("one")}
            store.writeBytes("first",t1,"a","one".toByteArray(),"two".toByteArray(),"c2"){a.writeText("two")}
            store.begin("first",t2)
            store.writeBytes("first",t2,"a","two".toByteArray(),null,"c3"){a.delete()}
            store.writeBytes("first",t2,"b",null,raw,"c4"){b.writeBytes(raw)}
            assertTrue(store.diff("first",t1,"a").contains("二进制"))
            b.writeText("concurrent")
            assertThrows(IllegalStateException::class.java){store.undoGroup("first",listOf(t2,t1))}
            assertFalse(a.exists())
            b.writeBytes(raw)
            assertEquals(2,store.undoGroup("first",listOf(t2,t1)))
            assertArrayEquals(raw,a.readBytes())
            assertFalse(b.exists())
            a.writeText("two")
            assertEquals(1,store.undoGroup("first",listOf(t1),"c2"))
            assertEquals("one",a.readText())
            assertEquals(1,store.undoGroup("first",listOf(t1),"c1"))
            assertArrayEquals(raw,a.readBytes())
        }finally{root.deleteRecursively()}
    }
    @Test fun directoryAndCallUndoRespectNewerChildrenAndLeaveRemainingTurnUndoable(){
        val root=Files.createTempDirectory("task-dirs").toFile()
        try{
            val store=TurnSnapshots(File(root,"journal.git"),root::resolve)
            val turn=UUID.randomUUID().toString()
            val dir=root.resolve("reports")
            val untracked=dir.resolve("my-note")
            val out=dir.resolve("report")
            store.begin("first",turn)
            store.directory("first",turn,"reports",true,"first"){check(dir.mkdir())}
            store.writeBytes("first",turn,"reports/report",null,byteArrayOf(4),"first"){out.writeBytes(byteArrayOf(4))}
            store.writeBytes("first",turn,"reports/report",byteArrayOf(4),byteArrayOf(6),"second"){out.writeBytes(byteArrayOf(6))}
            assertEquals(1,store.undoGroup("first",listOf(turn),"second"))
            assertArrayEquals(byteArrayOf(4),out.readBytes())
            untracked.writeText("manual")
            assertThrows(IllegalStateException::class.java){store.undo("first",turn)}
            assertEquals("manual",untracked.readText())
            assertTrue(out.exists())
            untracked.delete()
            assertEquals(2,store.undo("first",turn))
            assertFalse(dir.exists())
        }finally{root.deleteRecursively()}
    }
    @Test fun commonParserRoundTripsEscapesAndRejectsAmbiguousFields(){
        val json="""{"version":1,"name":"\u4e2d\u6587","steps":[{"kind":"prompt","prompt":"a\n\\\"\t\ud83c\udf33"}]}"""
        val spec=WorkflowParser.parse(json)
        assertEquals("中文",spec.name)
        assertEquals("a\n\\\"\t🌳",spec.steps.single().prompt)
        assertEquals(spec,WorkflowParser.parse(FlowDsl.encode(spec)))
        for(bad in listOf(json.replace("4e2d","4e2g"),json.replace("1,","1,\"version\":1,"))){
            assertThrows(IllegalArgumentException::class.java){WorkflowParser.parse(bad)}
        }
    }
    @Test fun disabledCapabilitiesBlockAliasesAndDependentTools(){
        assertFalse(ToolRegistry.enabled(codexPlanTool,planTool))
        assertFalse(ToolRegistry.enabled("read_lines","read_file"))
        assertFalse(ToolRegistry.enabled("transform_media","write_file"))
        assertFalse(ToolRegistry.enabled(callPythonTool,pythonTool))
        assertTrue(ToolRegistry.enabled("read_file","write_file"))
    }
    @Test fun lateFileAndDirectoryConflictsDoNotClobberConcurrentEdits(){
        val root=Files.createTempDirectory("undo-race").toFile()
        try{
            val dir=root.resolve("folder")
            val file=root.resolve("keep.txt").apply {writeText("old")}
            var hook:(String)->Unit={}
            val store=TurnSnapshots(root.resolve("log.git")){path->hook(path);root.resolve(path)}
            val id=UUID.randomUUID().toString()
            store.begin("first",id)
            store.directory("first",id,"folder",true,"c"){check(dir.mkdir())}
            store.write("first",id,file.name,"old","new"){file.writeText("new")}
            var reads=0
            hook={path->if(path==file.name && ++reads==2){check(dir.delete());dir.writeText("not a directory")}}
            assertThrows(IllegalStateException::class.java){store.undo("first",id)}
            assertEquals("not a directory",dir.readText())
            assertEquals("new",file.readText())
            check(dir.delete() && dir.mkdir())
            reads=0
            hook={path->if(path==file.name && ++reads==3)file.writeText("different")}
            assertThrows(IllegalStateException::class.java){store.undo("first",id)}
            assertEquals("different",file.readText())
            assertTrue(dir.isDirectory)
        }finally{root.deleteRecursively()}
    }
    @Test fun compensatedWriteDoesNotBlockUnrelatedUndo(){
        val root=Files.createTempDirectory("undo-net-zero").toFile()
        try{
            val file=root.resolve("original").apply {writeText("one")}
            val other=root.resolve("other")
            val store=TurnSnapshots(root.resolve("log.git"),root::resolve)
            val id=UUID.randomUUID().toString()
            store.begin("first",id)
            store.write("first",id,file.name,"one","two"){file.writeText("two")}
            store.write("first",id,file.name,"two","one"){file.writeText("one")}
            store.write("first",id,other.name,null,"text"){other.writeText("text")}
            file.writeText("mine")
            assertEquals(1,store.undo("first",id))
            assertEquals("mine",file.readText())
        }finally{root.deleteRecursively()}
    }
}
