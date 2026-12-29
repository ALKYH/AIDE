package com.alky.aide

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReadReceiptsTest {
    private val body="验证读取内容 ".repeat(80)
    private fun read(log:ReadReceipts,id:String,tool:String="read_file",path:String="a",
                     text:String=body,ok:Boolean=true,start:Int=1):JSONObject {
        val args=JSONObject().put("path",path)
        if(tool=="read_lines")args.put("start",start).put("count",3)
        val receipt=JSONObject().put("role","tool").put("content",text).put("tool_call_id",id)
            .put("aideToolSucceeded",ok)
        log.record(tool,args,receipt,ok)
        return receipt
    }

    @Test fun nativeDeduplicatesOnlyEqualResultsAndKeepsAllIds(){
        for(tool in listOf("list_root","list_files","read_file","git_diff","search_source","inspect_asset")){
            val log=ReadReceipts(false)
            val old=read(log,"1",tool)
            val other=read(log,"2",tool,"b")
            val latest=read(log,"3",tool)
            assertTrue(old.getString("content").length<80)
            assertEquals(body,other.getString("content"))
            assertEquals(body,latest.getString("content"))
            assertEquals(listOf("1","2","3"),listOf(old,other,latest).map {it.getString("tool_call_id")})
        }
    }

    @Test fun actionsErrorsAndChangedContentBreakReadContinuity(){
        for(tool in listOf("write_file","terminal_command","read_file","")){
            val log=ReadReceipts(false)
            val old=read(log,"1")
            if(tool.isBlank())log.clear() else read(log,"2",tool,ok=tool!="read_file")
            val current=read(log,"3")
            val changed=read(log,"4",text=body+"!")
            assertEquals(body,old.getString("content"))
            assertEquals(body,current.getString("content"))
            assertEquals(body+"!",changed.getString("content"))
        }
    }

    @Test fun codexKeepsSentResultsAndRefreshesFullTextOnThirdRead(){
        val log=ReadReceipts(true)
        val first=read(log,"1")
        val repeated=read(log,"2")
        assertEquals(body,first.getString("content"))
        assertTrue(repeated.getString("content").length<80)
        assertTrue(repeated.getBoolean("aideToolSucceeded"))
        assertEquals(body,read(log,"3").getString("content"))
        read(log,"4",path="other")
        assertEquals(body,read(log,"5").getString("content"))
    }

    @Test fun adjacentWindowsOnlyMergeMatchingNumberedLines(){
        val first="1  one\n2  "+body+"\n3  three"
        val next="2  "+body+"\n3  three\n4  four"
        for(codex in listOf(true,false)){
            for(suffix in listOf(next,next.replace("three","three!"),next.replace("three","changed"))){
                val log=ReadReceipts(codex)
                val a=read(log,"1","read_lines",text=first)
                val b=read(log,"2","read_lines",text=suffix,start=2)
                val older=a.getString("content")
                val newer=b.getString("content")
                assertTrue(older.startsWith("1  one\n"))
                assertTrue(newer.endsWith("4  four"))
                if(suffix!=next || codex)assertEquals(first,older) else assertFalse(body in older)
                if(suffix!=next || !codex)assertEquals(suffix,newer) else assertFalse(body in newer)
            }
        }
    }
}
