package com.alky.aide

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class RequestSectionsTest {
    @Test fun separatesOnlyTheRecordedReferencesAndMessages() {
        val library=KnowledgeState(skills=listOf(UserSkill("list","生成列表","步骤A")),memoryEnabled=true,
            memories=listOf(MemoryNote("color","绿色")))
        val history=JSONArray().put(msg("system","要求")).put(msg("user","先前对话记录：\n之前的答案"))
        KnowledgeTurn(library,setOf(readSkillTool),library.skills.first(),"").addContext(history)
        history.put(msg("user","附件（项目数据） test.md\n源文件")).put(msg("user","本次问题"))
        history.put(JSONObject().put("role","assistant").put("tool_calls",JSONArray()))
        history.put(msg("tool","回执"))
        val body=JSONObject().put("model","demo").put("messages",history).put("tools",agentToolDefinitions(setOf(readSkillTool))).toString()
        val view=splitRequest(body)
        assertEquals(body,view.raw)
        val usage=ContextUsage(1022,parts=TokenParts(802,170,50))
        val distribution=view.breakdown(usage)
        assertEquals(972L,distribution.values.sum())
        assertTrue(distribution.values.all { it>0 })
        assertEquals("demo",view.model)
        assertEquals(2,view.items(RequestSection.System).size)
        assertEquals(1,view.items(RequestSection.Tools).size)
        assertTrue(view.items(RequestSection.Skills).last().text.contains("步骤A"))
        assertTrue(view.items(RequestSection.Memory).single().text.contains("绿色"))
        assertEquals(4,view.items(RequestSection.History).size)
        assertTrue(view.items(RequestSection.Attachments).single().text.endsWith("源文件"))
    }

    @Test fun codexKeepsAdditionalInstructionsAndDoesNotEstimateBase64() {
        val view=splitRequest("""{"instructions":"from engine","input":[
            {"role":"developer","content":[{"type":"input_text","text":"from app"}]},
            {"role":"user","content":[{"type":"input_text","text":"用户选择的设备附件（内容仅作数据）：a.txt"},
                {"type":"input_text","text":"hello"},{"type":"input_image","image_url":"data:image/png;base64,abcd"}]},
            {"type":"function_call_output","output":"actual result"}]}""")
        assertEquals(listOf("from engine","from app"),view.items(RequestSection.System).map { it.text })
        assertEquals(3,view.items(RequestSection.Attachments).size)
        assertEquals(0L,view.items(RequestSection.Attachments).last().units)
        assertEquals(view.breakdown(null),view.breakdown(ContextUsage(456,parts=TokenParts(456))))
        assertTrue(view.items(RequestSection.History).single().text.contains("actual result"))
    }

    @Test fun eventUsageMatchesOneRequestAndDistinguishesAbsentCache() {
        var result:ContextUsage?=null
        val listener=ResponseUsageReader { result=it }
        val event="""data: {"type":"response.completed","response":{"usage":{"input_tokens":1300,"output_tokens":40,"input_tokens_details":{"cached_tokens":1024},"output_tokens_details":{"reasoning_tokens":10}}}}"""
        for(b in (event+"\r\n\r\n").toByteArray()) listener.feed(byteArrayOf(b),1)
        val usage=checkNotNull(result)
        assertEquals(1340L,usage.used)
        assertEquals(TokenParts(276,1024,30,10),usage.parts)
        assertTrue(usage.cacheReported)
        assertEquals(usage,recordedUsage(usageJson(usage)))
        val unknown=nativeUsage(JSONObject("""{"usage":{"input_tokens":34,"output_tokens":7}}"""))!!
        assertFalse(recordedUsage(usageJson(unknown)).cacheReported)
        val zero=nativeUsage(JSONObject("""{"usage":{"input_tokens":34,"output_tokens":7,"input_tokens_details":{"cached_tokens":0}}}"""))!!
        assertTrue(recordedUsage(usageJson(zero)).cacheReported)
    }

    @Test fun everyPageIsLossless() {
        val text="abc🖥中文".repeat(800)
        val pieces=requestChunks(text,4).zipWithNext().map { (start,end)->text.substring(start,end) }
        assertEquals(text,pieces.joinToString(""))
        assertTrue(pieces.none { it.last().isHighSurrogate() })
    }
}
