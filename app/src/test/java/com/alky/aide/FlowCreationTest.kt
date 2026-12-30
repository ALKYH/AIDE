package com.alky.aide

import java.io.StringWriter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FlowCreationTest {
    private val dsl="""{"version":1,"name":"检查","steps":[{"kind":"prompt","prompt":"核对数据"},
        {"kind":"condition","rule":"contains","match":"未完成","yes":[{"kind":"loop","repeat":2,
        "yes":[{"kind":"prompt","prompt":"第 {{index}} 次"}]}],"no":[{"kind":"prompt","prompt":"汇总"}]}]}"""
    private fun input()=JSONObject().put("spec",dsl)

    @Test fun bothEnginesOfferTheSameFixedEnvelopeOnlyInChat(){
        val tools=chatTools(emptySet(),emptySet(),false,true,workflow=true)
        val native=agentToolDefinitions(tools).getJSONObject(0).getJSONObject("function")
        val codex=codexToolDefinitions(tools,CodexSession()).getJSONObject(0)
        assertEquals(createFlowTool,native.getString("name"))
        assertEquals(createFlowTool,codex.getString("name"))
        assertEquals(native.getJSONObject("parameters").toString(),codex.getJSONObject("inputSchema").toString())
        assertFalse(codex.getJSONObject("inputSchema").getBoolean("additionalProperties"))
        assertFalse(createFlowTool in chatTools(emptySet(),emptySet(),true,false))
    }

    @Test fun codexRoundTripDeliversAValidatedFlowToTheSameTurn(){
        val messages="""
            {"id":1,"result":{}}
            {"id":2,"result":{"thread":{"id":"t"}}}
            {"id":3,"result":{"turn":{"id":"u"}}}
            {"id":11,"method":"item/tool/call","params":{"threadId":"t","turnId":"u","callId":"flow","tool":"create_workflow","arguments":${input()}}}
            {"method":"item/agentMessage/delta","params":{"threadId":"t","turnId":"u","itemId":"i","delta":"已保存"}}
            {"method":"turn/completed","params":{"threadId":"t","turn":{"id":"u","status":"completed"}}}
        """.trimIndent()
        val sent=StringWriter()
        val rpc=CodexRpc(messages.reader().buffered(),sent.buffered(),"/work","model")
        rpc.session=CodexSession(persistent=true)
        val history=JSONArray().put(msg("user","创建工作流"))
        val grants=setOf(createFlowTool)
        val answer=rpc.step(history,grants){}
        val spec=proposedFlow(checkNotNull(nativeToolArguments(answer)).single())
        assertEquals("检查",spec.name)
        history.put(answer).put(msg("tool",spec.outline()).put("tool_call_id","flow").put("aideToolSucceeded",true))
        assertEquals("已保存",rpc.step(history,grants){}.getString("content"))
        val frame=sent.toString().lineSequence().filter(String::isNotBlank).map(::JSONObject).single {it.optInt("id")==11}
        assertTrue(frame.getJSONObject("result").getBoolean("success"))
    }

    @Test fun proposalDoesNotAcceptForeignThreadsTimersOrMalformedBranches(){
        val spec=proposedFlow(input())
        assertEquals(spec,FlowDsl.parse(FlowDsl.encode(spec)))
        for(text in listOf("核对数据","未完成","重复 2 次","第 {{index}} 次","汇总"))assertTrue(text in spec.outline())
        for(args in listOf(input().put("thread","first"),input().put("schedule","daily"),
            input().put("spec",dsl.replace("repeat\":2","repeat\":60")),
            input().put("spec",dsl.replace("contains","unknown")),input().put("spec",JSONObject(dsl))))
            assertTrue(runCatching {proposedFlow(args)}.isFailure)
    }

    @Test fun creationKeepsReviewAndCannotBeMixedWithExecution(){
        val gate=ToolReviewPolicy()
        assertEquals(ReviewEffect.Ask,gate.evaluate(createFlowTool,input()).effect)
        assertEquals(ReviewEffect.Allow,gate.evaluate(createFlowTool,input(),access=ExecutionAccess.Auto).effect)
        assertEquals(ReviewEffect.Block,gate.copy(mode=ReviewMode.ReadOnly).evaluate(createFlowTool,input()).effect)
        val batch=call(createFlowTool,input())
        batch.getJSONArray("tool_calls").put(call("list_files").getJSONArray("tool_calls").get(0))
        assertTrue(runCatching {nativeToolArguments(batch)}.exceptionOrNull() is InvalidToolBatch)
    }
}
