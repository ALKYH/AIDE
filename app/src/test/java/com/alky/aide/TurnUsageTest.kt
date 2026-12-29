package com.alky.aide

import kotlinx.coroutines.runBlocking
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

    @Test fun nativeUsageAcrossStreamingPacketsUsesLatestTotalsAndKeepsDetails(){
        val events=listOf(
            """{"choices":[{"delta":{"content":"ok"}}],"usage":{"prompt_tokens":800,"cached_tokens":600,"context_window":10000}}""",
            """{"usage":{"completion_tokens":7,"total_tokens":807}}""",
            """{"usage":{"completion_tokens":25,"completion_tokens_details":{},"reasoning_tokens":8}}""",
            """{"usage":{"total_tokens":825}}""","[DONE]")
        val reports=mutableListOf<ContextUsage>()
        readChatEvents(events.joinToString(""){"data: "+it+"\n\n"}.reader(),{},reports::add)
        val last=reports.last()
        assertEquals(TokenParts(200,600,17,8),last.parts)
        assertEquals(825L,last.used)
        assertEquals(10000L,last.capacity)
        assertTrue(last.cacheReported)
        val early=NativeUsageReader()
        early.read(JSONObject("""{"usage":{"total_tokens":120}}"""))
        val late=early.read(JSONObject("""{"usage":{"prompt_tokens":90}}"""))!!
        assertEquals(120L,late.used)
        assertEquals(TokenParts(input=90,other=30),late.parts)
        val next=nativeUsage(JSONObject("""{"usage":{"prompt_tokens":90,"completion_tokens":4}}"""))!!
        assertFalse(next.cacheReported)
        assertEquals(TokenParts(90,0,4),next.parts)
    }

    @Test fun inconsistentNativeCacheDoesNotColorTheHeatmapOrPolluteRate(){
        val bad=nativeUsage(JSONObject("""{"usage":{"prompt_tokens":300,"prompt_cache_hit_tokens":280,"prompt_cache_miss_tokens":100}}"""))!!
        assertEquals(TokenParts(300),bad.parts)
        assertFalse(bad.cacheReported)
        assertNull(CacheCoverage.from(bad).rate)
        val split=nativeUsage(JSONObject("""{"usage":{"prompt_cache_hit_tokens":280,"prompt_cache_miss_tokens":100,"completion_tokens":4}}"""))!!
        assertEquals(TokenParts(100,280,4),split.parts)
    }

    @Test fun cacheRateWeightsOnlyReportedRequestsAcrossToolCallsAndReloads(){
        val records=mutableListOf<TurnUsage>()
        val meter=TurnMeter(16000,records::add)
        meter.record(ContextUsage(110,parts=TokenParts(0,100,10),cacheReported=true))
        meter.record(ContextUsage(903,parts=TokenParts(900,0,3),cacheReported=true))
        val first=TurnUsage.decode(records.last().encode())!!
        assertEquals(CacheCoverage(1000,100),first.coverage)
        assertEquals(903L,first.last.used)
        assertEquals(1013L,first.parts.total)
        assertEquals(0.1,first.coverage.rate!!,0.0001)
        val second=TurnMeter(null,records::add)
        second.record(ContextUsage(500,parts=TokenParts(250,250),cacheReported=true))
        second.record(ContextUsage(403,parts=TokenParts(400,0,3)))
        val report=RailReport(listOf(first,null,TurnUsage.decode(records.last().encode())))
        assertEquals(CacheCoverage(1500,350,true),report.coverage)
        assertEquals(350.0/1500,report.coverage.rate!!,0.0001)
        assertEquals(1900L,report.total.prompt)
        assertEquals(16L,report.total.completion)
        assertEquals(403L,report.latest?.used)
        val legacy=TurnUsage.decode("[200,100,3,0,0,303,0,false,false]")!!
        assertEquals(100L,legacy.parts.cached)
        assertNull(legacy.coverage.rate)
        assertTrue(legacy.coverage.partial)
        assertNull(TurnUsage.decode("[200,100,3,0,0,303,0,false,false,100,101,false]"))
    }

    @Test fun nativeTextFallbackSkipsBinaryDataButIncludesToolsAndMultimodalText(){
        val message=JSONObject("""{"role":"user","content":[{"text":"你好"},{"type":"image_url","image_url":"abc"}]}""")
        val payload=JSONObject().put("messages",org.json.JSONArray().put(message))
        val answer=JSONObject().put("content","test")
        val first=estimateNativeUsage(payload,answer)
        assertTrue(first.estimated)
        assertEquals(TokenParts(input=5,output=1),first.parts)
        message.getJSONArray("content").getJSONObject(1).put("image_url","x".repeat(100000))
        assertEquals(first,estimateNativeUsage(payload,answer))
        payload.put("tools",org.json.JSONArray().put("get_weather"))
        assertTrue(estimateNativeUsage(payload,answer).used>first.used)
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
        assertEquals(1,index.hit(.648f,.005f))
        assertEquals(1,index.hit(.653f,.005f))
        assertNull(index.hit(.4f,.005f))
        assertNull(index.hit(1f,.005f))
        assertEquals(4f,index.target(.65f),.0001f)
        assertEquals(3f,index.target(.11f),.0001f)
        assertEquals(0,index.turn(.6499f))
        assertEquals(1,index.turn(.65f))
        assertEquals(0,RailIndex(rows.take(1)).count)
        val groups=index.bands(.2f)
        assertEquals(listOf(RailBand(0,1,.06f),RailBand(1,3,.65f)),groups)
    }

    @Test fun longRailUsesOneMeasuredMapAndKeepsPublishedTargetsImmutable()=runBlocking {
        val rows=List(4096){i->ConversationRow(i*500,if(i%2==0)"你" else "助手","正文\n".repeat(i%50+1),null)}
        val heights=RailHeights(320f,2f,1f,true)
        heights.measure(rows[1],480)
        val first=heights.index(rows)
        assertEquals(2048,first.count)
        assertEquals(480f,first.rowHeight(1),.1f)
        heights.measure(rows[1],480)
        assertSame(first,heights.index(rows))
        val before=first.point(1)
        heights.measure(rows[1],960)
        val changed=heights.index(rows)
        assertNotSame(first,changed)
        assertEquals(960f,changed.rowHeight(1),.1f)
        assertEquals(before,first.point(1),0f)
        assertTrue(changed.point(1)>before)
        assertEquals(4000f,changed.target(changed.point(2000)),.01f)
        val appended=heights.index(rows+ConversationRow(4096*500,"你","再问一次",null))
        assertEquals(2049,appended.count)
        assertEquals(960f,appended.rowHeight(1),.1f)
        val replacement=rows.toMutableList().also {it[1]=it[1].copy(body="替换内容")}
        val refreshed=heights.index(replacement)
        assertEquals(2048,refreshed.count)
        assertTrue(refreshed.rowHeight(1)<960f)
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
