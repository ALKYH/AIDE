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
        val style=TokenStyle(8,17,10,11,7,6)
        assertEquals(style,TokenStyle.decode(style.encode()))
        assertEquals(TokenStyle(3,25,6,3,4,0),TokenStyle.decode("0,100,n/a,0"))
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

    @Test fun densityAndTailAffectOnlyVisiblePixels(){
        fun counts(gain:Int,tail:Int):Pair<Int,Int>{
            val trails=TokenTrails(Random(96))
            val pixels=TokenPixels(500,500,3)
            trails.advance(1,TokenInbox.Batch(500,0),10,gain)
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

    @Test fun priorityChoosesOneColorAndIsClearedBetweenFrames(){
        val pixels=TokenPixels(6,10,8)
        pixels.offer(2,8,0)
        pixels.offer(2,24,3)
        pixels.offer(2,16,1)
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
            assertTrue(pixels.sizes.sum() in 2..48*2*12*2)
        }
        val small=TokenPixels(1,1,4)
        field.render(small)
        assertEquals(2,small.sizes.sum())
    }
}
