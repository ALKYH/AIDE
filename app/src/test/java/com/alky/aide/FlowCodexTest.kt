package com.alky.aide

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class FlowCodexTest {
    @Test fun routeHasNoInteractiveToolsAndOnlyLiveDeltasCount() {
        val session=CodexSession(persistent=true,interactions=false,summary=TurnSummary("local",0,"test"))
        assertEquals(0,codexToolDefinitions(emptySet(),session).length())
        val events="""
            {"id":1,"result":{}}
            {"id":2,"result":{"thread":{"id":"t"}}}
            {"id":3,"result":{"turn":{"id":"u"}}}
            {"method":"heartbeat","params":{"threadId":"t","turnId":"u","delta":"pong"}}
            {"method":"item/agentMessage/delta","params":{"threadId":"other","turnId":"u","itemId":"b","delta":"other"}}
            {"method":"item/agentMessage/delta","params":{"threadId":"t","turnId":"u","itemId":"a","delta":""}}
            {"method":"item/agentMessage/delta","params":{"threadId":"t","turnId":"u","itemId":"c","phase":"commentary","delta":"Checking"}}
            {"method":"item/agentMessage/delta","params":{"threadId":"t","turnId":"u","itemId":"d","phase":"final_answer","delta":"YES"}}
            {"method":"turn/completed","params":{"threadId":"t","turn":{"id":"u","status":"completed"}}}
        """.trimIndent()
        val rpc=CodexRpc(events.reader().buffered(),StringWriter().buffered(),"/test","model")
        rpc.session=session
        var pulses=0
        val answer=rpc.step(JSONArray().put(msg("user","判断")),emptySet(),{}){pulses++}
        assertEquals("YES",answer.getString("content"))
        assertEquals(2,pulses)
    }

    @Test fun onlyPlainTextCanInheritTheForegroundTask() {
        val target=PromptTarget("","test",ModelEngine.Native,AgentMode.EXECUTE)
        val item=PendingPrompt("继续",target)
        assertTrue(item.backgroundEligible)
        assertFalse(item.copy(text="/device").backgroundEligible)
        assertFalse(item.copy(path="notes.md").backgroundEligible)
        assertFalse(item.copy(directory="Downloads").backgroundEligible)
    }
}
