package com.alky.aide

import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TokenFlowTest {
    private val flow=TokenFlow()
    private val sink=TokenInbox().also {flow.inbox=it}
    private val pulse=TokenPulse(flow)
    private val batch=TokenInbox.Batch()

    private fun expect(up:Long,down:Long,inbox:TokenInbox=sink){
        inbox.drain(batch)
        assertEquals(up,batch.up)
        assertEquals(down,batch.down)
    }

    @Test fun preferencesClampAndRetainBothMeasurementEndpoints(){
        val style=TokenStyle(8,17,10,11,6)
        assertEquals(style,TokenStyle.decode(style.encode()))
        assertEquals(TokenStyle(3,25,6,3,0),TokenStyle.decode("0,100,n/a,0"))
    }

    @Test fun transportCountsUtf8BytesExactlyOnceAndBlendsInQuarterTokens(){
        val body="a中🙂".toByteArray()
        for(weight in listOf(0,5,10)){
            val target=TokenInbox(weight)
            flow.inbox=target
            val local=TokenPulse(flow)
            val out=java.io.ByteArrayOutputStream()
            out.countRequest {local}.use {it.write(body);it.write(7)}
            body.inputStream().countReply {local}.use {
                assertEquals(97,it.read())
                assertEquals(body.size-1,it.readBytes().size)
            }
            local.up("text")
            local.down("好")
            expect((4L*(10-weight)+32L*(body.size+1)*weight)/10,
                (4L*(10-weight)+32L*body.size*weight)/10,target)
            assertArrayEquals(body+7.toByte(),out.toByteArray())
        }
    }

    @Test fun endpointsAndFractionalFragmentsSurviveDrainBoundaries(){
        assertEquals(10,TokenStyle.decode("4,12,7,8,16,10").bitShare)
        for(weight in listOf(0,3,10)){
            val target=TokenInbox(weight)
            val trails=TokenTrails(Random(9))
            var total=0
            repeat(40){
                target.add(1,0)
                target.bytes(1,0)
                target.drain(batch)
                total+=trails.heads(0,batch.up)
            }
            assertEquals((10*(10-weight)+320*weight)/10,total)
        }
    }

    @Test fun densityAndTailAffectOnlyVisiblePixels(){
        fun counts(count:Int,tail:Int):Pair<Int,Int>{
            val trails=TokenTrails(Random(96))
            val pixels=TokenPixels(500,500,3)
            trails.advance(1,TokenInbox.Batch(count*4L,0),10)
            trails.render(pixels,tail)
            return pixels.sizes[0] to pixels.sizes.sum()
        }
        assertTrue(counts(12,8).first>counts(2,8).first)
        assertTrue(counts(4,16).second>counts(4,3).second)
    }

    @Test fun fractionalEstimatesIgnoreImagesAndDoNotRoundEachDelta(){
        val parts=JSONArray().put(JSONObject().put("type","text").put("text","中文ABC"))
            .put(JSONObject().put("type","image_url").put("image_url","data:image/jpeg;base64,"+"x".repeat(8000)))
        pulse.request(JSONArray().put(JSONObject().put("content",parts)))
        "stream".forEach {pulse.down(it.toString())}
        expect(11,6)
        assertEquals(400000L,textUnits("文".repeat(100000)))
        expect(0,0)
    }

    @Test fun streamingUsesGeneratedTextAndFunctionArgumentsOnly(){
        val events=listOf(
            """{"choices":[{"delta":{"content":"A"}}]}""",
            """{"choices":[{"delta":{"content":"好","tool_calls":[{"index":0,"id":"ignore-me","function":{"name":"test","arguments":"{}"}}]}}]}""",
            """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
            "[DONE]"
        ).joinToString(""){"data: $it\n\n"}
        readChatEvents(events.reader(),{},{},pulses=pulse)
        expect(0,11)
    }

    @Test fun providerTotalsFillOnlyDeficitsAndNeverReplayMissedTraffic(){
        pulse.up("test")
        pulse.down("好")
        val parts=TokenParts(100,20,15,5)
        val report=TurnUsage(parts,ContextUsage(parts.total),false)
        pulse.calibrate(report.copy(estimated=true))
        expect(4,4)
        pulse.calibrate(report)
        pulse.calibrate(report)
        expect(476,76)
        flow.inbox=null
        pulse.down("hidden")
        val next=TokenInbox()
        flow.inbox=next
        pulse.down("ok")
        pulse.calibrate(report.copy(parts=TokenParts(900,0,60)))
        expect(0,0)
        expect(0,2,next)
    }

    @Test fun cacheReportsDistinguishZeroFromMissingAndInvalidCounts(){
        fun usage(extra:String)=nativeUsage(JSONObject("""{"usage":{"prompt_tokens":100,"completion_tokens":80,$extra}}"""))!!
        assertNull(usage(""""prompt_tokens_details":{}""").missShare)
        assertNull(usage(""""prompt_cache_hit_tokens":null""").missShare)
        assertNull(usage(""""prompt_cache_hit_tokens":101""").missShare)
        assertNull(usage(""""prompt_cache_hit_tokens":24,"prompt_cache_miss_tokens":50""").missShare)
        assertEquals(1f,usage(""""prompt_tokens_details":{"cached_tokens":0}""").missShare)
        assertEquals(0f,usage(""""input_tokens_details":{"cached_tokens":100}""").missShare)
        assertEquals(.25f,usage(""""prompt_tokens_details":{},"prompt_cache_hit_tokens":75""").missShare)
        assertEquals(.1f,usage(""""prompt_cache_miss_tokens":10""").missShare)
        val codex=codexUsage(JSONObject("""{"last":{"inputTokens":80,"cachedInputTokens":30,"totalTokens":120}}"""))!!
        assertEquals(.625f,codex.missShare)
        assertNull(codex.copy(estimated=true).missShare)
        assertNull(codexUsage(JSONObject("""{"last":{"inputTokens":80,"totalTokens":80}}"""))!!.missShare)
    }

    @Test fun correctionsFollowCurrentRequestAndCrossNeitherTurnsNorDirections(){
        val first=ContextUsage(40,parts=TokenParts(10,30),cacheReported=true)
        val second=ContextUsage(40,parts=TokenParts(0,40),cacheReported=true)
        for(blend in listOf(0,5,10)){
            val source=TokenFlow()
            val target=TokenInbox(blend).also {source.inbox=it}
            val local=TokenPulse(source)
            val meter=TurnMeter(null,local::calibrate)
            fun send(){
                local.bytesSent(64)
                local.up("中".repeat(40))
                target.drain(batch)
                assertEquals((160L*(10-blend)+64*32L*blend)/10,batch.up)
            }
            send()
            val active=checkNotNull(batch.cache)
            assertEquals(0f,active.miss)
            meter.record(first)
            assertEquals(.25f,active.miss)
            expect(0,0,target)
            send()
            val following=checkNotNull(batch.cache)
            assertNotSame(active,following)
            assertEquals(.25f,following.miss)
            meter.record(second)
            assertEquals(0f,following.miss)
            assertEquals(.25f,active.miss)
            expect(0,0,target)
            send()
            meter.record(first)
            val nextTurn=TokenPulse(source)
            nextTurn.up("中文")
            nextTurn.bytesSent(8)
            target.drain(batch)
            assertEquals(.25f,batch.cache!!.miss)
            nextTurn.calibrate(TurnUsage(TokenParts(2),ContextUsage(2,estimated=true),true))
            assertEquals(0f,batch.cache!!.miss)
            nextTurn.down("确认")
            nextTurn.bytesReceived(8)
            target.drain(batch)
            assertNull(batch.cache)
            assertTrue(batch.down>0)
        }
    }

    @Test fun streamingCacheReportUpdatesInFlightHeadsWithoutReplayingPrompt(){
        pulse.up("中".repeat(40))
        pulse.down("中".repeat(20))
        sink.drain(batch)
        val field=TokenTrails(Random(51))
        val pixels=TokenPixels(300,900,4)
        field.advance(0,batch)
        field.render(pixels)
        assertEquals(0,pixels.sizes[6])
        val down=(3..5).map {pixels.points[it].copyOf(pixels.sizes[it])}
        val ordinary=pixels.sizes.sum()
        val events="""data: {"usage":{"prompt_tokens":40,"prompt_tokens_details":{"cached_tokens":30}}}

data: [DONE]

"""
        readChatEvents(events.reader(),{},{},pulses=pulse)
        field.render(pixels)
        assertEquals(10,pixels.sizes[6]/2)
        assertEquals(30,pixels.sizes[0]/2)
        assertEquals(ordinary,pixels.sizes.sum())
        for(i in 3..5)assertArrayEquals(down[i-3],pixels.points[i].copyOf(pixels.sizes[i]),0f)
        pulse.observeCache(ContextUsage(40,parts=TokenParts(40),cacheReported=true))
        field.render(pixels)
        assertEquals(40,pixels.sizes[6]/2)
        assertEquals(0,pixels.sizes[0])
        expect(0,0)
    }

    @Test fun mixedFramesAndFullBitBurstsStayProportionalAndBounded(){
        sink.add(120,0,CacheSignal(0f))
        sink.add(40,0,CacheSignal(1f))
        sink.drain(batch)
        assertEquals(.25f,batch.cache!!.miss)
        // Space columns apart so overlap priority cannot hide a sampled head.
        val positions=object:Random(){
            private val values=Random(77)
            private var step=0
            override fun nextBits(bitCount:Int)=values.nextBits(bitCount)
            override fun nextFloat()=(step++%1024)/1024f
        }
        val field=TokenTrails(positions)
        val pixels=TokenPixels(1024,120,4)
        batch.up=Long.MAX_VALUE
        field.advance(0,batch)
        field.render(pixels)
        assertEquals(trailCapacity/4,pixels.sizes[6]/2)
        assertEquals(trailCapacity*3/4,pixels.sizes[0]/2)
        val visible=pixels.sizes.sum()
        field.advance(0,TokenInbox.Batch(400,0,CacheSignal(1f)))
        field.render(pixels)
        assertEquals(visible,pixels.sizes.sum())
        assertEquals(trailCapacity/4,pixels.sizes[6]/2)
    }

    @Test fun priorityChoosesOneColorAndIsClearedBetweenFrames(){
        val pixels=TokenPixels(6,10,8)
        pixels.offer(2,8,7)
        pixels.offer(2,24,3)
        pixels.offer(2,16,6)
        pixels.finish()
        assertEquals(2,pixels.sizes.sum())
        assertEquals(2,pixels.sizes[3])
        pixels.offer(2,8,1)
        pixels.finish()
        assertEquals(2,pixels.sizes[1])
        assertEquals(0,pixels.sizes[3])
    }

    @Test fun opposingTrailsMoveByElapsedTimeAndStop(){
        val field=TokenTrails(Random(42))
        val pixels=TokenPixels(80,120,8)
        field.advance(10,TokenInbox.Batch(4,4))
        field.render(pixels)
        assertEquals(2,pixels.sizes[0])
        assertEquals(2,pixels.sizes[3])
        val input=pixels.points[0][1]
        val output=pixels.points[3][1]
        field.advance(200_000_010,batch)
        field.render(pixels)
        // Even the slowest trail covers at least 18% of the viewport in 200 ms.
        assertTrue(input-pixels.points[0][1]>=21*8f)
        assertTrue(pixels.points[3][1]-output>=21*8f)
        field.advance(1_400_000_010,batch)
        field.render(pixels)
        assertFalse(field.moving)
        assertEquals(0,pixels.sizes.sum())
    }

    @Test fun sustainedDeltasAllowOldPixelsToReachTheOtherHalf(){
        val field=TokenTrails(Random(85))
        val pixels=TokenPixels(60,100,6)
        repeat(72){field.advance(16_666_667L*it,TokenInbox.Batch(20,20))}
        field.render(pixels)
        assertTrue((1 until pixels.sizes[0] step 2).any {pixels.points[0][it]<300f})
        assertTrue((1 until pixels.sizes[3] step 2).any {pixels.points[3][it]>300f})
    }

    @Test fun denseTrafficStaysBoundedAndCanBeResized(){
        val field=TokenTrails(Random(31))
        val pixels=TokenPixels(95,144,14)
        val large=TokenInbox.Batch(Long.MAX_VALUE,Long.MAX_VALUE)
        repeat(1000){
            field.advance(16_666_667L*it,large)
            field.render(pixels)
            assertTrue(pixels.sizes.sum() in 2..trailCapacity*2*12*2)
        }
        val small=TokenPixels(1,1,4)
        field.render(small)
        assertEquals(2,small.sizes.sum())
    }
}
