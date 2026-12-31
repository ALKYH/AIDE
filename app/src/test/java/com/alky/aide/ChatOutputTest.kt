package com.alky.aide

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ChatOutputTest {
    private fun event(delta:String)="data: "+"""{"choices":[{"index":0,"delta":$delta}]}"""+"\n\n"

    @Test fun fragmentedToolsAndTextShareAStream(){
        val text=event("""{"content":"你好"}""")+event("""{"content":" ⭐"}""")
        val head=event("""{"tool_calls":[{"index":0,"id":"one","function":{"name":"list_","arguments":"{"}}]}""")
        val tail=event("""{"tool_calls":[{"index":0,"function":{"name":"files","arguments":"}"}}]}""")
        val updates=mutableListOf<String>()
        val result=readChatEvents((text+head+tail+"data: [DONE]\n\n").reader(),updates::add)
        assertEquals("你好 ⭐",updates.last())
        assertEquals(updates.last(),result.getString("content"))
        val tool=result.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("one",tool.getString("id"))
        assertEquals("list_files",tool.getJSONObject("function").getString("name"))
        assertEquals(0,JSONObject(tool.getJSONObject("function").getString("arguments")).length())
    }

    @Test fun streamErrorRetriesOnlyExplicitRejectionsBeforeAnyOutput(){
        val error="data: "+"""{"error":{"code":"rate_limit_exceeded"}}"""+"\n\n"
        val retry=assertThrows(ModelRetry.Status::class.java){
            readChatEvents((event("""{"role":"assistant"}""")+error).reader()){}
        }
        assertEquals(429,retry.code)
        for(previous in listOf("""{"content":"partial"}""","""{"reasoning_content":"partial"}""",
            """{"tool_calls":[{"index":0,"id":"a","function":{"name":"git"}}]}""")){
            assertThrows(IllegalStateException::class.java){readChatEvents((event(previous)+error).reader()){}}
        }
        assertThrows(IllegalStateException::class.java){
            readChatEvents(error.replace("rate_limit_exceeded","insufficient_quota").reader()){}
        }
    }

    @Test fun missingSingleToolIndexIsAcceptedButChangingIdsAreNot(){
        val head=event("""{"tool_calls":[{"id":"one","function":{"name":"list_","arguments":"{"}}]}""")
        val tail=event("""{"tool_calls":[{"function":{"name":"files","arguments":"}"}}]}""")
        val end="data: [DONE]\n\n"
        val result=readChatEvents((head+tail+end).reader()){}
        assertEquals("one",result.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        assertThrows(IllegalArgumentException::class.java){
            readChatEvents((head+head.replace("one","two")+tail+end).reader()){}
        }
    }

    @Test fun disconnectedStreamKeepsVisibleTextAndNeverReturnsPartialTools(){
        val updates=mutableListOf<String>()
        assertThrows(IllegalStateException::class.java){
            readChatEvents(event("""{"content":"尚未完成"}""").reader(),updates::add)
        }
        assertEquals("尚未完成",updates.last())
    }

    @Test fun markdownRolePrefixesKeepTheirTextAndUndoOffsets(){
        val body="助手 · ```text\n\n工具 · inside a code block\n```\n\n你 · quoted text"
        val encoded=encodeChatLine(body)
        assertEquals(listOf(ChatLine(0,body),ChatLine(encoded.length+2,"你 · next")),
            chatLines(encoded+"\n\n你 · next"))
        assertTrue(chatLines("").isEmpty())
    }

    @Test fun activeStreamOutlivesIdleDeadlineAndStallsCancelWork(){
        kotlinx.coroutines.runBlocking {
            withModelProgress(500){progress->
                repeat(4){kotlinx.coroutines.delay(155);progress()}
            }
        }
        var cancelled=false
        assertThrows(java.net.SocketTimeoutException::class.java){
            kotlinx.coroutines.runBlocking {
                withModelProgress<Unit>(100){
                    try {kotlinx.coroutines.awaitCancellation()} finally {cancelled=true}
                }
            }
        }
        assertTrue(cancelled)
    }

    @Test fun streamFramingDoesNotConsumeTheAnswerBudget(){
        val chunk=event("""{"content":"好","metadata":"${"x".repeat(2048)}"}""")
        val result=readChatEvents((chunk.repeat(1100)+"data: [DONE]\n\n").reader()){}
        assertEquals("好".repeat(1100),result.getString("content"))
    }

    @Test fun outputLimitKeepsTextButDoesNotDispatchPartialTools(){
        val updates=mutableListOf<String>()
        val cut=event("""{"content":"已完成部分","tool_calls":[{"index":0,"id":"a","function":{"name":"write_file","arguments":"{"}}]}""")+
            "data: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n"
        assertThrows(IllegalStateException::class.java){readChatEvents(cut.reader(),updates::add)}
        assertEquals("已完成部分",updates.last())
    }

    @Test fun oversizedSingleEventIsRejected(){
        assertThrows(IllegalArgumentException::class.java){
            readChatEvents("x".repeat(2*1024*1024+1).reader()){}
        }
    }

    @Test fun tailStartsAtAnIntactUtf8Character(){
        val file=File.createTempFile("aide-log",".txt")
        try{
            file.writeText("第一行\n第二行\n完成")
            assertEquals("成",readLogTail(file,5))
            assertEquals(file.readText(),readLogTail(file,4096))
        }finally{file.delete()}
    }
    @Test fun usageOnlyStreamEventUpdatesTheRingWithoutReplacingTheReply(){
        val counts=mutableListOf<ContextUsage>()
        val text="data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n"+
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":200,\"completion_tokens\":25,\"context_window\":900}}\n\ndata: [DONE]\n\n"
        val response=readChatEvents(text.reader(),{},counts::add)
        assertEquals("ok",response.getString("content"))
        assertEquals(.25f,counts.single().fraction!!,0f)
        assertNull(ContextUsage(3).fraction)
        assertEquals(1f,ContextUsage(200,100).fraction!!,0f)
    }
}
