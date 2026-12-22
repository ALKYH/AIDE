package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentWorkflowTest {
    @Test fun planCannotInheritMutatingSkillOrSandboxInput() {
        val all=setOf("list_files","write_file","install_apk","sandbox_tap")
        assertEquals(setOf("list_files"),permittedTools(all,AgentMode.PLAN,setOf("create_run_kotlin")))
        assertTrue(permittedTools(all,AgentMode.EXECUTE,setOf("git_diff")).isEmpty())
        assertFalse("checkpoint_goal" in modelTools(all,AgentMode.PLAN))
        assertTrue("checkpoint_goal" in modelTools(all,AgentMode.GOAL))
    }
    @Test fun localPlanWorksWithReadPermissionDisabled() {
        val history=JSONArray().put(msg("user",kotlinRunPrompt))
        val plan=localPlan(history,emptySet())
        assertFalse(plan.has("tool_calls"))
        assertTrue(plan.getString("content").contains(kotlinRunPrompt))
    }
    @Test fun olderOutputIsBoundedWithoutDroppingToolCallIds() {
        val history=JSONArray().put(msg("tool","0123456789").put("tool_call_id","a"))
            .put(msg("tool","recent").put("tool_call_id","b"))
        compactToolOutput(history,8)
        assertEquals("a",history.getJSONObject(0).getString("tool_call_id"))
        assertTrue(history.getJSONObject(0).getString("content").startsWith("01\n"))
        assertEquals("recent",history.getJSONObject(1).getString("content"))
    }
    @Test fun longToolLoopsRetainLatestBatchesAndInstructions(){
        val history=JSONArray().put(msg("system","rules")).put(msg("user","task"))
        repeat(500){i->
            val calls=JSONArray().put(JSONObject().put("id","a$i")).put(JSONObject().put("id","b$i"))
            history.put(msg("assistant","").put("tool_calls",calls))
            history.put(msg("tool","a").put("tool_call_id","a$i")).put(msg("tool","b").put("tool_call_id","b$i"))
            trimToolExchanges(history,1200)
        }
        assertEquals("rules",history.getJSONObject(0).getString("content"))
        assertEquals("task",history.getJSONObject(1).getString("content"))
        assertEquals(8,history.length())
        assertEquals("a498",history.getJSONObject(2).getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        assertEquals("b499",history.getJSONObject(7).getString("tool_call_id"))
    }
}
