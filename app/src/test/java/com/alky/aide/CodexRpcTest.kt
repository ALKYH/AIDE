package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class CodexRpcTest {
    @Test fun toolRoundTripUsesGrantsAndStreamsOnlyThisTurn() {
        val messages = """
            {"id":1,"result":{}}
            {"id":2,"result":{"thread":{"id":"t"}}}
            {"id":3,"result":{"turn":{"id":"u"}}}
            {"method":"item/agentMessage/delta","params":{"threadId":"other","turnId":"u","itemId":"x","delta":"other"}}
            {"id":11,"method":"item/tool/call","params":{"threadId":"t","turnId":"u","tool":"write_file"}}
            {"id":"req","method":"item/tool/call","params":{"threadId":"t","turnId":"u","callId":"call","tool":"read_file","arguments":{"path":"a.kt"}}}
            {"method":"item/agentMessage/delta","params":{"threadId":"t","turnId":"u","itemId":"i","delta":"答"}}
            {"method":"item/completed","params":{"threadId":"t","turnId":"u","item":{"type":"agentMessage","id":"i","text":"答复"}}}
            {"method":"turn/completed","params":{"threadId":"t","turn":{"id":"u","status":"completed"}}}
        """.trimIndent()
        val sent = StringWriter()
        val rpc = CodexRpc(messages.reader().buffered(),sent.buffered(),"/work","model")
        val history = JSONArray().put(msg("system","inspect only")).put(msg("user","读取文件"))
        val grants = setOf("read_file")
        val answer = rpc.step(history,grants) { fail("Unrelated thread") }
        val call = answer.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("call",call.getString("id"))
        history.put(answer).put(msg("tool","用户已拒绝").put("tool_call_id","call").put("aideToolSucceeded",false))
        val chunks = mutableListOf<String>()
        assertEquals("答复",rpc.step(history,grants,chunks::add).getString("content"))
        assertEquals(listOf("答","答复"),chunks)
        val frames = sent.toString().lineSequence().filter(String::isNotBlank).map(::JSONObject).toList()
        val params = frames.first { it.optString("method")=="thread/start" }.getJSONObject("params")
        assertEquals(0,params.getJSONArray("environments").length())
        val tools = params.getJSONArray("dynamicTools")
        assertEquals(1,tools.length())
        assertEquals("read_file",tools.getJSONObject(0).getString("name"))
        assertTrue(frames.any { it.optInt("id")==11 && it.has("error") })
        assertFalse(frames.last().getJSONObject("result").getBoolean("success"))
    }

    @Test fun projectedCallUsesOriginalReceiptAndRejectsUnadvertisedWrite(){
        val messages="""
            {"id":1,"result":{}}
            {"id":2,"result":{"thread":{"id":"t"}}}
            {"id":3,"result":{"turn":{"id":"u"}}}
            {"id":10,"method":"item/tool/call","params":{"threadId":"t","turnId":"u","tool":"filesystem","callId":"blocked","arguments":{"action":"write","path":"a.kt","content":"x"}}}
            {"id":11,"method":"item/tool/call","params":{"threadId":"t","turnId":"u","tool":"filesystem","callId":"ok","arguments":{"action":"read","path":"a.kt"}}}
            {"method":"item/completed","params":{"threadId":"t","turnId":"u","item":{"type":"agentMessage","id":"i","text":"ok"}}}
            {"method":"turn/completed","params":{"threadId":"t","turn":{"id":"u","status":"completed"}}}
        """.trimIndent()
        val sent=StringWriter()
        val rpc=CodexRpc(messages.reader().buffered(),sent.buffered(),"/work","model")
        val scope=ProjectedTools(setOf("read_file"),codex=true)
        val history=JSONArray().put(msg("user","read"))
        val answer=rpc.step(history,scope){}
        val call=ToolBatchResolver(scope).resolve(answer)!!.single()
        assertEquals("filesystem",call.wireName)
        assertEquals("read_file",call.legacyId)
        assertEquals("ok",call.callId)
        history.put(answer).put(msg("tool","ok").put("tool_call_id",call.callId).put("aideToolSucceeded",true))
        rpc.step(history,scope){}
        val frames=sent.toString().lineSequence().filter(String::isNotBlank).map(::JSONObject).toList()
        assertTrue(frames.any {it.optInt("id")==10 && it.has("error")})
        assertTrue(frames.single {it.optInt("id")==11}.getJSONObject("result").getBoolean("success"))
    }

    @Test fun pythonVirtualWritesDoNotChangeTheHostSandbox() {
        val messages = """
            {"id":1,"result":{}}
            {"id":2,"result":{"thread":{"id":"t"}}}
            {"id":3,"result":{"turn":{"id":"u"}}}
            {"method":"turn/completed","params":{"threadId":"t","turn":{"id":"u","status":"completed"}}}
        """.trimIndent()
        for (allowed in listOf(setOf("read_file"), setOf(pythonTool), setOf(registerPythonTool))) {
            val sent = StringWriter()
            val rpc = CodexRpc(messages.reader().buffered(),sent.buffered(),"/test","model")
            rpc.step(JSONArray().put(msg("user","test")),allowed) {}
            val options = sent.toString().lineSequence().map(::JSONObject)
                .first { it.optString("method")=="thread/start" }.getJSONObject("params")
            assertEquals("read-only", options.getString("sandbox"))
            assertEquals("read_file" !in allowed,"writable virtual" in options.getString("developerInstructions"))
        }
    }

    @Test fun resumedInstructionsOnlyReferenceGrantedPythonNames(){
        val scope=ProjectedTools(setOf(pythonTool,registerPythonTool),codex=true)
        val guide=resumedPythonGuide(scope)
        assertTrue("python(execute)" in guide)
        assertTrue("python(register|update|delete)" in guide)
        assertFalse("run_python" in guide || "python(call)" in guide)
        assertTrue("run_python" in resumedPythonGuide(ProjectedTools(scope,true,"*")))
    }

    @Test fun providerAddressKeepsConfiguredHostAndPath() {
        assertEquals("https://host.test/v1",codexBaseUrl("https://host.test"))
        assertEquals("https://host.test/nested/v1",codexBaseUrl("https://host.test/nested/v1/chat/completions"))
        assertEquals("https://host.test/nested/v1",codexBaseUrl("https://host.test/nested/v1/responses"))
        assertThrows(IllegalArgumentException::class.java) { codexBaseUrl("http://host.test/v1") }
        assertThrows(IllegalArgumentException::class.java) { codexBaseUrl("https://host.test/v1?route=other") }
    }
}
