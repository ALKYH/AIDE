package com.alky.aide

import java.io.StringWriter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatPrefixTest {
    private val library = KnowledgeState(memoryEnabled=true, skills=listOf(
        UserSkill("weekly","整理本周进度","只在读取后使用正文"),
        UserSkill("hidden","不发送","",enabled=false)),
        memories=listOf(MemoryNote("language","中文"),MemoryNote("test","disabled",false)))
    private val source = PrefixInputs(AgentContext(unboundScheme,false,false),AgentMode.EXECUTE,
        setOf("read_file","write_file",pythonTool,"gradle_build"),library,
        library.allowedKnowledge(true,ToolReviewPolicy()),ModelEngine.Native,"请先给结论","","")

    @Test fun onlyAdvertisedDescriptionsCount() {
        val result=source.build()
        assertEquals(1,result.memories)
        assertEquals(1,result.skills)
        assertTrue(result.skillTokens>0 && result.memoryTokens>0)
        assertTrue(result.instructions.any { source.extra in it })
        val updated=library.copy(skills=listOf(library.skills.first().copy(body="test".repeat(500))))
        assertEquals(result,source.copy(library=updated).build())
        val revoked=source.copy(library=library.copy(memoryEnabled=false), knowledgeTools=emptySet()).build()
        assertEquals(0L,revoked.memoryTokens)
        assertEquals(0L,revoked.skillTokens)
        assertTrue(revoked.tools.none { it.name=="knowledge" })
        assertTrue(revoked.total<result.total)
    }

    @Test fun toolSelectionTracksProjectAndMode() {
        val native=source.build()
        assertTrue(native.tools.all { JSONObject(it.schema).has("function") })
        assertTrue(native.tools.any { it.name=="interaction" && "plan" in it.schema })
        assertTrue(native.tools.any { it.name==createFlowTool })
        assertFalse(source.copy(workflowAllowed=false).build().tools.any { it.name==createFlowTool })
        assertTrue(native.tools.none { it.name=="build" && "gradle" in it.schema })
        val global=source.copy(context=source.context.copy(deviceProject=true)).build()
        assertTrue(global.tools.none { it.name=="filesystem" && ("\"read\"" in it.schema || "\"write\"" in it.schema) })
        assertTrue(detachedScope in global.instructions)
        val plan=source.copy(mode=AgentMode.PLAN,knowledgeTools=library.allowedKnowledge(false,ToolReviewPolicy())).build()
        assertTrue(plan.instructions.any { it.startsWith("Plan mode") })
        assertEquals(setOf("filesystem","knowledge","interaction"),plan.tools.map { it.name }.toSet())
    }

    @Test fun codexMatchesThreadStartPayload() {
        val result=source.copy(engine=ModelEngine.Codex).build()
        val messages = """
            {"id":1,"result":{}}
            {"id":2,"result":{"thread":{"id":"t"}}}
            {"id":3,"result":{"turn":{"id":"u"}}}
            {"method":"turn/completed","params":{"threadId":"t","turn":{"id":"u","status":"completed"}}}
        """.trimIndent()
        val sent=StringWriter()
        val rpc=CodexRpc(messages.reader().buffered(),sent.buffered(),"/test","model")
        rpc.session=CodexSession(persistent=true)
        val allowed=ProjectedTools(setOf("read_file","write_file",pythonTool,createFlowTool)+source.knowledgeTools,true,interactions=true)
        val history=JSONArray().put(msg("system",allowed.instructions(source.context.instructions(allowed))))
        history.addChatRules(source.mode,"","",true,true,source.extra,allowed)
        KnowledgeTurn(library,source.knowledgeTools,null,"测试").addContext(history,allowed)
        rpc.step(history.put(msg("user","测试")),allowed) {}
        val options=sent.toString().lineSequence().map(::JSONObject)
            .first { it.optString("method")=="thread/start" }.getJSONObject("params")
        assertEquals(options.getString("developerInstructions"),result.instructions.joinToString("\n"))
        val dynamic=options.getJSONArray("dynamicTools")
        assertEquals(List(dynamic.length()){dynamic.getJSONObject(it).toString()},result.tools.map { it.schema })
        assertTrue(result.tools.any { it.name=="interaction" && "inProgress" in it.schema })
        assertTrue(result.tools.all { JSONObject(it.schema).has("inputSchema") })
    }
}
