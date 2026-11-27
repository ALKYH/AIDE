package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EditorWorkflowTest {
    @Test fun searchAndReplaceUseTheSameCoordinates() {
        val text="first\r\n   Value value\r\n"
        val hits=findInText("A.kt",text,"value",10)
        assertEquals(listOf(2 to 4,2 to 10),hits.map {it.line to it.column})
        val next=replaceAt(text,2,10,"value","other")
        assertEquals("first\r\n   Value other\r\n",next)
        assertThrows(IllegalArgumentException::class.java){replaceAt(next,2,10,"value","bad")}
    }
    @Test fun redoBranchesAndExternalEditsDoNotResurrectOldText() {
        val edits=EditHistory()
        edits.record("a","ab")
        assertEquals("a",edits.undo("ab"))
        assertEquals("ab",edits.redo("a"))
        edits.undo("ab");edits.record("a","ac")
        assertFalse(edits.canRedo("ac"))
        assertFalse(edits.canUndo("external"))
    }
    @Test fun offlineAssistantCanProposeOneEditThenVerifyIt() {
        val history=JSONArray().put(msg("user","把 src/A.kt 中的「old」改为「new」并运行项目测试"))
        fun request(name:String,output:String):JSONObject {
            val answer=localStep(history){error("Unexpected template")}
            val call=answer.getJSONArray("tool_calls").getJSONObject(0)
            val fn=call.getJSONObject("function")
            assertEquals(name,fn.getString("name"))
            history.put(answer).put(msg("tool",output).put("tool_call_id",call.getString("id")))
            return JSONObject(fn.getString("arguments"))
        }
        request("read_file","first\n  old")
        val edit=request("replace_at","已修改 src/A.kt")
        assertEquals(2,edit.getInt("line"))
        assertEquals(3,edit.getInt("column"))
        request("run_project_tests","JUnit · 通过 1")
        assertTrue(localStep(history){""}.getString("content").contains("JUnit · 通过 1"))
    }
}
