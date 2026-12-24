package com.alky.aide

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ModelEffortTest {
    @Test fun missingAndExplicitlyEmptyCapabilitiesDiffer(){
        assertTrue(effortOptions("{}","custom").containsAll(listOf("low","medium","high")))
        assertTrue(effortOptions("""{"custom":[]}""","custom").isEmpty())
        assertTrue(effortOptions("{}",offlineModel).isEmpty())
        assertTrue(effortOptions("{}","").isEmpty())
        assertNotEquals(effortKey("a","model"),effortKey("b","model"))
        assertNotEquals(effortKey("a","model"),effortKey("a","other"))
    }
    @Test fun supportsSeveralAdvertisedFormatsAndDeduplicates(){
        val raw="""{"a":["low",{"reasoningEffort":"medium"},{"reasoning_effort":"high"},"low",
            {"effort":"xhigh"},null,{},"bad value",1]}"""
        val levels=effortOptions(raw,"a")
        assertEquals(listOf("low","medium","high","xhigh"),levels)
        assertEquals(listOf("低","中","高","极高"),levels.map(::effortLabel))
    }
    @Test fun nativeDisplayDeltasNeverPolluteAnswer(){
        val trace=TurnSummary("thread",0,"turn")
        val samples=listOf(
            """{"reasoning_content":"检查依赖"}""",
            """{"reasoning_summary":"和模块","reasoning_content":"不可重复"}""",
            """{"reasoning_details":[{"type":"reasoning.encrypted","data":"ignored"}]}""",
            """{"content":"结果"}"""
        )
        val input=samples.joinToString(""){"data: {\"choices\":[{\"delta\":$it}]}\n\n"}+"data: [DONE]\n\n"
        val reply=readChatEvents(input.reader(),{},{},summary=trace)
        assertTrue(trace.streaming.value)
        assertEquals("结果",reply.getString("content"))
        assertEquals("检查依赖和模块",trace.flush())
        assertFalse(trace.streaming.value)
        trace.nextRequest()
        assertTrue(trace.waiting.value)
        assertFalse(trace.streaming.value)
    }
    @Test fun codexCommentaryStreamsOnceAndFinalTextRemainsAnAnswer(){
        val summary=TurnSummary("t",0,"test")
        val messages=listOf(
            """{"id":1,"result":{}}""","""{"id":2,"result":{"thread":{"id":"t"}}}""",
            """{"id":3,"result":{"turn":{"id":"r"}}}""",
            """{"method":"item/started","params":{"threadId":"t","turnId":"r","item":{"type":"agentMessage","phase":"commentary","id":"a"}}}""",
            """{"method":"item/agentMessage/delta","params":{"threadId":"t","turnId":"r","itemId":"a","delta":"核对"}}""",
            """{"method":"item/completed","params":{"threadId":"t","turnId":"r","item":{"type":"agentMessage","id":"a","phase":"commentary","text":"核对版本"}}}""",
            """{"method":"item/completed","params":{"threadId":"t","turnId":"r","item":{"id":"b","type":"reasoning","summary":[{"type":"summary_text","text":"整理结果"}]}}}""",
            """{"method":"item/completed","params":{"threadId":"t","turnId":"r","item":{"type":"agentMessage","id":"c","phase":"final_answer","text":"已完成"}}}""",
            """{"method":"turn/completed","params":{"threadId":"t","turn":{"id":"r","status":"completed"}}}""")
        val events=mutableListOf<String>()
        val rpc=CodexRpc(messages.joinToString("\n").reader().buffered(),java.io.StringWriter().buffered(),"/root","m")
        rpc.session=CodexSession(summary=summary)
        val reply=rpc.step(JSONArray().put(msg("user","检查")),emptySet()){events+=it}
        assertEquals("核对版本\n整理结果",summary.flush())
        assertEquals(listOf("已完成"),events)
        assertEquals("已完成",reply.getString("content"))
    }
}
