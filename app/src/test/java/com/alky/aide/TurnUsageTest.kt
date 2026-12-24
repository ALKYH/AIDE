package com.alky.aide

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TurnUsageTest {
    @Test fun chatCompletionsDoesNotCountCacheAndReasoningTwice() {
        val message="""{"usage":{"prompt_tokens":400,"prompt_tokens_details":{"cached_tokens":110},
            "completion_tokens":142,"completion_tokens_details":{"reasoning_tokens":20},"context_length":64000}}"""
        val result=nativeUsage(JSONObject(message))!!
        assertEquals(TokenParts(290,110,122,20),result.parts)
        assertEquals(542L,result.used)
        assertEquals(64000L,result.capacity)
    }

    @Test fun responsesFormatAndUnclassifiedRemainder(){
        val reply="""{"usage":{"input_tokens":40,"output_tokens":18,"total_tokens":61,
            "input_tokens_details":{"cached_tokens":12},"output_tokens_details":{"reasoning_tokens":2}}}"""
        assertEquals(TokenParts(28,12,16,2,3),nativeUsage(JSONObject(reply))!!.parts)
        assertEquals(TokenParts(0,14),TokenParts.split(14,94,81,444,1099))
        assertNull(nativeUsage(JSONObject("""{"usage":{}}""")))
    }

    @Test fun codexResumeIgnoresOtherTurnsAndReplayedCounters(){
        val value=codexUsage(JSONObject("""{"modelContextWindow":8000,
            "total":{"totalTokens":32040},"last":{"inputTokens":150,"cachedInputTokens":90,
            "outputTokens":45,"reasoningOutputTokens":21,"totalTokens":195}}"""))!!
        val stored=mutableListOf<TurnUsage>()
        val meter=TurnMeter(1024,stored::add)
        meter.record(value)
        meter.record(value)
        meter.record(value.copy(counter=32235))
        assertEquals(2,stored.size)
        assertEquals(TokenParts(120,180,48,42),stored.last().parts)
        assertEquals(195L,stored.last().last.used)
        assertEquals(8000L,stored.last().last.capacity)
    }

    @Test fun usageSurvivesReloadWithoutExposingPayloads(){
        val records=mutableListOf<TurnUsage>()
        val meter=TurnMeter(2048,records::add)
        meter.record(ContextUsage(75,estimated=true))
        meter.record(ContextUsage(120,parts=TokenParts(40,0,80)))
        val stored=TurnUsage.decode(records.last().encode())!!
        assertEquals(TokenParts(40,0,80,0,75),stored.parts)
        assertTrue(stored.estimated)
        assertEquals(ContextUsage(120,2048),stored.last)
        assertNull(TurnUsage.decode("corrupt"))
        assertNull(TurnUsage.decode("[-2,5,0,0,0,2,1,false,true]"))
    }

    @Test fun denseHeatmapPreservesAllTokensAndSeparatesUnknownUsage(){
        val sample=TurnUsage(TokenParts(25,40,80,5),ContextUsage(150),false)
        val turns=List(5000){if(it%5==0)null else sample}
        val index=RailIndex(List(turns.size){ConversationRow(it,"你","",null)})
        val bins=heatBins(turns,index.bands(1f/54))
        assertTrue(bins.size in 53..54)
        assertEquals(RailReport(turns).total,bins.reduce(TokenParts::plus))
        assertEquals(4000,RailReport(turns).reported)
        assertEquals(600000L,bins.sumOf {it.total})
    }

    @Test fun groupedToolsAndLongAnswersKeepTheirParentTurn(){
        val index=RailIndex(listOf("你","工具","助手","你","助手","你").mapIndexed {i,r->ConversationRow(i*5,r,"",null)})
        assertEquals(listOf(0,3,5),index.anchors)
        for(i in index.rows.indices){
            val fraction=index.fraction(i,.45f)
            assertEquals(i+.45f,index.target(fraction),.0001f)
        }
        assertEquals(2,index.turn(1f))
        assertEquals(3f,index.target(index.point(1)),.001f)
    }

    @Test fun dotsAndSeekUseActualMessageHeightsAndOnlyRealUserEntries(){
        val rows=listOf("助手","你","工具","助手","你","助手","你","助手").mapIndexed {i,r->ConversationRow(i,r,"",null)}
        val measured=listOf(60f,50f,0f,540f,50f,100f,50f,150f)
        val index=RailIndex(rows){measured[it.offset]}
        assertEquals(listOf(1,4,6),index.anchors)
        assertEquals(.06f,index.point(0),.0001f)
        assertEquals(.65f,index.point(1),.0001f)
        assertEquals(.8f,index.point(2),.0001f)
        assertEquals(.65f,index.snap(.648f,.005f),.0001f)
        assertEquals(4f,index.target(.65f),.0001f)
        assertEquals(3f,index.target(.11f),.0001f)
        assertEquals(0,index.turn(.6499f))
        assertEquals(1,index.turn(.65f))
        assertEquals(0,RailIndex(rows.take(1)).count)
        val groups=index.bands(.2f)
        assertEquals(listOf(RailBand(0,1,.06f),RailBand(1,3,.65f)),groups)
    }

    @Test fun unvisitedLongMarkdownTakesMoreRoomThanAShortAnswer(){
        val rows=listOf("你","助手","你","助手","你").mapIndexed {i,role->
            ConversationRow(i,role,if(i==1)"一段测试文字\n".repeat(60) else "好",null)
        }
        val sizes=RailHeights(338f,2.5f,1f,true)
        val map=RailIndex(rows,sizes::height)
        assertTrue(map.point(1)-map.point(0) > 4*(map.point(2)-map.point(1)))
    }
}
