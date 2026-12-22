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
