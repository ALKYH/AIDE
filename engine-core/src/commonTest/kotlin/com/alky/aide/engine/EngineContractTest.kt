package com.alky.aide.engine

import kotlin.test.*

class EngineContractTest {
    @Test fun rejectUnknownOrDuplicatedFields(){
        val json="""{"version":1,"name":"draft","steps":[{"kind":"prompt","prompt":"hello"}]}"""
        assertEquals("hello",WorkflowParser.parse(json).steps.single().prompt)
        assertFails {WorkflowParser.parse(json.replace("hello","\\x"))}
        assertFails {WorkflowParser.parse(json.replace("1,","1,\"version\":1,"))}
    }
    @Test fun cannotBroadenGrantsOrReopenCompletedTask(){
        val rules=mapOf("export" to setOf("write"),"write" to setOf("read"))
        val original=setOf("export","write","read")
        assertTrue(CapabilityScope.filter(original,setOf("read"),rules).isEmpty())
        assertFalse(TaskStage.Completed.canMoveTo(TaskStage.Queued))
        assertTrue(TaskStage.Running.canMoveTo(TaskStage.WaitingApproval))
        assertFails {FileScope.validate("a/../b")}
        assertFalse(FileScope.inside("a","aa/letter"))
    }
    @Test fun nestedToolsRetainBothParents(){
        val turn=ExecutionContext("project","chat","turn","turn","workflow","run",background=true)
        val tool=turn.child("tool")
        assertEquals("tool",tool.change("run_python").toolCallId)
        assertEquals("run",tool.change("run_python").runId)
        assertEquals("turn",tool.turnId)
    }
}
