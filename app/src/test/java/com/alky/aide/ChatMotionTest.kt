package com.alky.aide

import androidx.compose.ui.geometry.Rect
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class ChatMotionTest {
    private fun row(pos:Int,id:String)=ConversationRow(pos,"工具","@"+id,null)

    @Test fun appendPreservesPriorUndoOffsetsAndReopensTheLastGroup(){
        val cache=ConversationRows()
        val groups=TimelineGroups()
        val kind={_:String->ToolKind("turn","read")}
        var text=""
        fun verify(next:String):List<ConversationRow>{
            text=next
            val rows=cache.read(text,false)
            val fresh=ConversationRows()
            assertEquals(fresh.read(text,false),rows)
            assertEquals(fresh.read(text,true),cache.read(text,true))
            val grouped=groups.read(rows,kind)
            assertEquals(groupTools(rows.asReversed(),kind),grouped)
            assertSame(grouped,groups.read(rows,kind))
            return rows
        }
        val first=verify(encodeChatLine("你 · 😀\n\n助手 · 这是引用")+"\n\n工具 · @r")
        val second=verify(text+"\n\n工具 · @s\n\n工具 · @t")
        assertSame(first.last(),second.last())
        assertEquals(0,first.first().undoOffset)
        assertNull(second[2].undoOffset)
        assertEquals(listOf("r","s","t"),groups.read(second,kind).batches.values.single())
        verify(text+"\n\n助手 · 完成\n\n你 · 再做一次\n\n工具 · @a")
        verify(text+"\n\n工具 · @b")
        verify(text+"\n\n\u2063你 · 正文")
        verify(text.replace("完成","重做"))
        verify(text.take(7))
        verify("")
        verify("助手 · 没有前一轮")
        verify(text+"\n\n工具 · @y")
    }

    @Test fun thoughtPreviewFollowsLastToolWithoutDetachingFromItsOriginalTurn(){
        val cache=ConversationRows()
        fun checkPlacement(body:String,expected:Int){
            val rows=cache.read(body,false).asReversed()
            assertEquals(listOf(expected to 0),rows.indices.mapNotNull {i->thoughtOwner(rows,i)?.let {i to it}})
            assertNull(thoughtOwner(rows,rows.size))
        }
        val first="你 · 检查项目"
        checkPlacement(first,0)
        val tools=first+"\n\n工具 · @a\n\n工具 · @b"
        checkPlacement(tools,2)
        checkPlacement(tools+"\n\n助手 · 检查结束",2)
        checkPlacement(first+"\n\n助手 · 进度\n\n工具 · @b\n\n助手 · 完成",2)
    }

    @Test fun sameFamilyStaysInOrderAndStopsAtBoundaries(){
        val read=ToolKind("a",toolFamily("read_file"))
        val kinds=mapOf("r" to read,"s" to ToolKind("a",toolFamily("search_source")),
            "w" to ToolKind("a",toolFamily("write_file")),"r2" to read.copy(turn="b"),
            "question" to ToolKind("a",toolFamily(askUserTool)))
        val rows=listOf(row(1,"r"),row(2,"s"),row(3,"w"),row(4,"r"),row(5,"question"),
            row(6,"s"),ConversationRow(7,"助手","已找到",null),row(8,"r"),row(9,"r2"))
        val grouped=groupTools(rows,kinds::getValue)
        assertEquals(mapOf(1 to listOf("r","s")),grouped.batches)
        assertEquals(listOf(1,3,4,5,6,7,8,9),grouped.rows.map {it.offset})
    }
    @Test fun homogeneousBatchesAndSingleReadsShareOneToggle(){
        val read=ToolKind("turn",toolFamily("read_file"))
        val rows=(1..5).map {row(it,it.toString())}
        val out=groupTools(rows){if(it=="3")read else read.copy(familyBatch=true)}
        assertEquals(mapOf(1 to listOf("1","2","3","4","5")),out.batches)
        assertEquals(1,out.rows.single().offset)
        assertTrue(groupTools(rows.take(1)){read.copy(familyBatch=true)}.batches.containsKey(1))
    }
    @Test fun multiCallEnvelopeKeepsUndoOnFirstKey(){
        val batch=ToolKind("turn","文件读取","batch")
        val rows=listOf(row(1,"r"),row(2,"w").copy(undoOffset=0),row(3,"r2"))
        val out=groupTools(rows){when(it){"r2"->batch.copy(batch="");"w"->batch.copy(family="文件修改");else->batch}}
        assertEquals(mapOf(1 to listOf("r","w")),out.batches)
        assertEquals(0,out.rows.first().undoOffset)
        assertEquals(listOf(1,3),out.rows.map {it.offset})
    }

    @Test fun mixedReadsJoinAcrossBatchesButNeverAcrossActions(){
        val operations=listOf("list_root","list_files","read_file","read_lines","search_source","inspect_asset",
            "git_status","git_diff","git_review","inspect_release","read_test_results","list_artifacts",inspectApkTool,
            previewFileTool,readSkillTool,listPythonTools,"sandbox_inspect","sandbox_frame")
        val kinds=operations.mapIndexed {i,name->
            ToolKind("a",toolFamily(name),batch=if(i in 2..10)"old-"+i/3 else "")
        }+listOf(ToolKind("a",toolFamily("write_file")),ToolKind("a",toolFamily("list_root")),
            ToolKind("a",toolFamily("git_status"),hasPrelude=true),ToolKind("b",toolFamily("read_file")))
        val grouped=groupTools(kinds.indices.map {row(it,it.toString())}){kinds[it.toInt()]}
        assertEquals(operations.indices.map {it.toString()},grouped.batches.values.single())
        assertEquals(5,grouped.rows.size)
        for(action in listOf("terminal_command","write_file","replace_at","transform_media",manageSkillTool,
            memoryTool,phoneTool,"run_project_tests","sandbox_tap","unknown"))assertFalse(action,isReadTool(action))
    }

    @Test fun toolDeckUsesFiveEntriesAndHonorsExplicitChoice(){
        assertTrue(toolDeckOpen(5,null,false))
        assertFalse(toolDeckOpen(6,null,false))
        assertTrue(toolDeckOpen(1000,true,false))
        assertFalse(toolDeckOpen(2,false,false))
        assertTrue(toolDeckOpen(300,false,true))
        assertEquals(5..8,toolPage(10,0))
        assertEquals(1..4,toolPage(10,5))
        assertEquals(0..0,toolPage(10,1))
        assertTrue(0 in toolPage(10,0,0))
        assertTrue(8 in toolPage(10,1,8))
        assertTrue(toolPage(1,0).isEmpty())
        val visited=mutableListOf<Int>()
        var page=toolPage(1000,0)
        while(true){
            assertTrue(page.count()<=4)
            visited.addAll(page)
            if(page.first==0)break
            page=toolPage(1000,page.first)
        }
        assertEquals((0..998).toList(),visited.sorted())
    }

    @Test fun compactReadReceiptsKeepPartialAndProseResultsHonest(){
        assertEquals("2 项 · /",readReceiptSummary("list_root","path · /","data/\nsystem/\n"))
        assertEquals("部分目录条目 · /",readReceiptSummary("list_root","path · /","x".repeat(16000)))
        assertEquals("已列出部分文件",readReceiptSummary("list_files","","a.kt\nb.kt\n…"))
        assertEquals("2 行 · a.kt",readReceiptSummary("read_lines","path · a.kt\nstart · 7","7  a\n8  b"))
        assertEquals("返回 2 处匹配 · foo",readReceiptSummary("search_source","query · foo","a.kt:4:8  foo\nb.kt:2:3  foo"))
        assertNull(readReceiptSummary("search_source","query · foo","没有匹配的源码"))
        assertNull(readReceiptSummary("search_source","query · foo","已找到 2 个结果"))
        assertNull(readReceiptSummary("read_file","path · a.kt","已读取 a.kt · 30 字符"))
    }
    @Test fun resultsHaveOnePulseAndSendLandsExactly(){
        val values=(0..100).map {resultTint(it/100f)}
        assertEquals(0f,values.first())
        assertEquals(0f,values.last())
        assertTrue(values.take(25).zipWithNext().all {it.second>=it.first})
        assertTrue(values.drop(24).zipWithNext().all {it.second<=it.first})
        val from=Rect(0f,540f,400f,660f)
        val to=Rect(220f,10f,400f,62f)
        assertEquals(from,flightRect(from,to,0f))
        assertEquals(to,flightRect(from,to,1f))
        val middle=flightRect(from,to,.5f)
        assertTrue(middle.width in to.width..from.width && middle.top in to.top..from.top)
    }
    @Test fun streamingSummaryIsSeparateFromAnswerAndOnlyUsesPublicFields(){
        val trace=TurnSummary("t",0,"a")
        val events=listOf(
            """{"reasoning_summary":"读取入口\n"}""",
            """{"reasoning_details":[{"type":"reasoning.summary","summary":"比对配置"},{"type":"reasoning.encrypted","data":"ignored"}]}""",
            """{"content":"完成"}"""
        ).joinToString(""){"data: {\"choices\":[{\"delta\":$it}]}\n\n"}+"data: [DONE]\n\n"
        val answer=readChatEvents(events.reader(),{},{},summary=trace)
        assertEquals("完成",answer.getString("content"))
        assertEquals("读取入口\n比对配置",trace.flush())
        assertFalse(answer.toString().contains("比对配置"))
        trace.nextRequest()
        trace.append("native",0,"下一步")
        assertEquals("读取入口\n比对配置\n下一步",trace.flush())
        trace.append("native",0,"x".repeat(9000))
        assertEquals(8192,trace.flush().length)
    }
    @Test fun codexSummaryUsesMatchingTurnAndReconcilesCompletion(){
        val trace=TurnSummary("t",0,"a")
        val lines=listOf("""{"id":1,"result":{}}""","""{"id":2,"result":{"thread":{"id":"t"}}}""",
            """{"id":3,"result":{"turn":{"id":"r"}}}""",
            """{"method":"item/reasoning/summaryTextDelta","params":{"threadId":"x","turnId":"r","itemId":"wrong","delta":"ignored"}}""",
            """{"method":"item/reasoning/summaryTextDelta","params":{"threadId":"t","turnId":"r","itemId":"i","delta":"第一项"}}""",
            """{"method":"item/completed","params":{"threadId":"t","turnId":"r","item":{"id":"i","type":"reasoning","summary":["第一项","第二项"],"content":["ignored"]}}}""",
            """{"method":"turn/completed","params":{"threadId":"t","turn":{"id":"r","status":"completed"}}}""")
        val output=StringWriter()
        val rpc=CodexRpc(lines.joinToString("\n").reader().buffered(),output.buffered(),"/work","m")
        rpc.session=CodexSession(summary=trace)
        val reply=rpc.step(JSONArray().put(msg("user","hello")),emptySet()){}
        assertEquals("",reply.getString("content"))
        assertEquals("第一项\n第二项",trace.flush())
        assertTrue(output.toString().contains("\"summary\":\"auto\""))
    }
}
