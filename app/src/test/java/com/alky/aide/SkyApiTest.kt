package com.alky.aide

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

class SkyApiTest {
    @Test fun parentContextStaysInUserDataAcrossReplanningAndImageFallback(){
        val parent=PhoneParent(SkyBinding("project","thread"),"你 · 沿用薄荷色\n助手 · 明白")
        for(only in listOf(true,false)){
            val frame=SkyFrame("new",if(only)"" else "/9j/"+"a".repeat(80),"button [0,0,22,32] Open",only)
            val original=JSONArray().put(msg("system","device")).put(skyInitialRequest("查看",frame))
            val scoped=parent.scope(original)
            val messages=skyChatRequest("test",scoped,setOf(SkyTool.Observe.wire)).getJSONArray("messages")
            assertEquals("device",messages.getJSONObject(0).getString("content"))
            assertTrue(messages.getJSONObject(1).toString().contains("薄荷色"))
            assertEquals(scoped.toString(),parent.scope(original).toString())
            assertFalse(original.toString().contains("薄荷色"))
            if(!only)assertEquals(3,messages.getJSONObject(1).getJSONArray("content").length())
        }
    }

    @Test fun planningDoesNotAdvertisePerStepCallsOrLeakClientFlags(){
        val system=msg("system","device").put("aidePlanOnly",true)
        val first=JSONArray().put(system).put(skyInitialRequest("查询",SkyFrame("id","/9j/xyz","")))
        val request=skyChatRequest("m",first,tools)
        assertFalse(request.has("tools"))
        assertFalse(request.has("parallel_tool_calls"))
        assertFalse(request.toString().contains("aidePlanOnly"))
        system.remove("aidePlanOnly")
        assertEquals(2,skyChatRequest("m",first,tools).getJSONArray("tools").length())
    }
    private val observe=SkyTool.Observe.wire
    private val tap=SkyTool.Tap.wire
    private val tools=setOf(observe,tap)
    private fun request(id:String,name:String=observe,args:String="{}")=
        JSONObject().put("role","assistant").put("content",JSONObject.NULL)
            .put("tool_calls",JSONArray().put(JSONObject().put("id",id).put("type","function")
                .put("function",JSONObject().put("name",name).put("arguments",args))))
    private fun image(id:String,c:String)=SkyReceipt("",SkyFrame(id,"/9j/"+c.repeat(48),"untrusted"),true).toolResult(id)
    private val history=JSONArray().put(msg("user","Tap one")).put(request("first")).put(image("first","A"))
    @Test fun controlsOnlyFramesRoundTripWithoutImages(){
        val frame=SkyFrame("node","","button [10,20,60,90] Open",controlsOnly=true)
        val h=JSONArray().put(msg("system","device")).put(skyInitialRequest("Read",frame))
        val first=skyChatRequest("m",h,tools).toString()
        assertTrue(first.contains("Open"))
        assertFalse(first.contains("image_url"))
        expireSkyFrame(h,"Read")
        h.put(request("step")).put(SkyReceipt("",frame.copy(controls="Result"),true).toolResult("step"))
        val next=skyChatRequest("m",h,tools).toString()
        assertTrue(next.contains("Result"))
        assertFalse(next.contains("Open") || next.contains("image_url") || next.contains("aideControlsOnly"))
        h.getJSONObject(3).remove("aideControlsOnly")
        assertThrows(org.json.JSONException::class.java){skyChatRequest("m",h,tools)}
    }
    @Test fun realtimeOnlyIncludesCurrentFrameAndAllowedTools(){
        val url=skyRealtimeUrl("https://example.com/service/v1/responses","gpt-realtime")
        assertEquals("https://example.com/service/v1/realtime?model=gpt-realtime",url.toString())
        for(bad in listOf("http://localhost","https://key@example.com","https://example.com?token=1"))
            assertTrue(runCatching {skyRealtimeUrl(bad,"rt")}.isFailure)
        expireSkyFrame(history,"Tap one")
        history.put(request("second")).put(image("second","B"))
        val payload=skyRealtimeRequest(history,tools).getJSONObject("response")
        assertEquals("none",payload.getString("conversation"))
        assertEquals(2,payload.getJSONArray("tools").length())
        assertFalse(payload.toString().contains("AAAAAAAAA"))
        assertTrue(payload.toString().contains("BBBBBBBBB"))
        assertEquals(1,Regex("input_image").findAll(payload.toString()).count())
        assertTrue(runCatching {skyRealtimeRequest(history,tools+"run_shell")}.isFailure)
    }
    @Test fun realtimeRejectsIncompleteAndParallelActions(){
        val action=JSONObject().put("type","function_call").put("name",observe).put("call_id","abc").put("arguments","{}")
        val output=JSONArray().put(action)
        val response=JSONObject().put("status","incomplete").put("output",output)
        assertTrue(runCatching {skyRealtimeAnswer(response)}.isFailure)
        response.put("status","completed")
        assertEquals(observe,skyCall(skyRealtimeAnswer(response),tools)?.name)
        output.put(action)
        assertTrue(runCatching {skyCall(skyRealtimeAnswer(response),tools)}.isFailure)
    }
    @Test fun exactLocalCommandsRejectAmbiguityAndDestructiveActions(){
        val quick=checkNotNull(SkyQuickTap.parse("点击 Count 3 次"))
        assertEquals(3,quick.count)
        val frame=SkyFrame("ticket","", "button [10,24,120,60] COUNT")
        val args=checkNotNull(quick.resolve(frame))
        assertEquals("ticket",args.getString("frame"))
        assertEquals(65,args.getInt("x"))
        assertNull(quick.resolve(frame.copy(controls=frame.controls+"\n"+frame.controls)))
        assertNull(SkyQuickTap.parse("点击 删除")!!.resolve(frame.copy(controls="button [10,24,120,60] 删除")))
        assertNull(SkyQuickTap.parse("点击 Count 8 次"))
        assertNull(SkyQuickTap.parse("不要点击 Count"))
    }
    @Test fun speechGateIgnoresSilenceAndIsolatedSpikesAndFiresOnlyOnce(){
        val gate=SpeechOnset()
        val signal=ByteArray(640){if(it%2==0)0 else (if(it%40<20)5 else -5).toByte()}
        val quiet=ByteArray(640)
        assertFalse(gate.feed(signal,640))
        assertFalse(gate.feed(quiet,640))
        repeat(2){assertFalse(gate.feed(signal,640))}
        assertTrue(gate.feed(signal,640))
        assertFalse(gate.feed(signal,640))
    }
    @Test fun firstChatRequestCarriesTaskTicketAndImageWithoutObserveRoundTrip(){
        val frame=SkyFrame("ticket","/9j/"+"A".repeat(48),"button [1,2,3,4] 7")
        val initial=skyInitialRequest("点击 7",frame)
        val history=JSONArray().put(msg("system","device")).put(initial)
        val items=skyChatRequest("m",history,tools).getJSONArray("messages")
        assertEquals(2,items.length())
        val parts=items.getJSONObject(1).getJSONArray("content")
        assertEquals("点击 7",parts.getJSONObject(0).getString("text"))
        val data=JSONObject(parts.getJSONObject(1).getString("text"))
        assertEquals(frame.id,data.getString("frame"))
        assertEquals(frame.controls,data.getString("controls"))
        assertEquals("data:image/jpeg;base64,"+frame.jpeg,parts.getJSONObject(2).getJSONObject("image_url").getString("url"))
        history.put(request("click",tap,"""{"frame":"ticket","x":2,"y":3}""")).put(image("click","B"))
        assertThrows(IllegalArgumentException::class.java){skyChatRequest("m",history,tools)}
        history.put(1,msg("user","点击 7"))
        val next=skyChatRequest("m",history,tools).toString()
        assertFalse(next.contains("A".repeat(48)))
        assertTrue(next.contains("B".repeat(48)))
        assertTrue(next.contains("点击 7"))
    }
    @Test fun rejectsRemoteInitialFrame(){
        val initial=skyInitialRequest("任务",SkyFrame("id","/9j/xyz",""))
        initial.getJSONArray("content").getJSONObject(2).getJSONObject("image_url").put("url","https://example.invalid")
        assertThrows(IllegalArgumentException::class.java){
            skyChatRequest("m",JSONArray().put(msg("system","device")).put(initial),tools)
        }
    }
    @Test fun sameToolsNoProjectOrPrivateFields(){
        val envelope=skyChatRequest("vision",history,tools)
        val names=envelope.getJSONArray("tools")
        assertEquals(2,names.length())
        val fn=names.getJSONObject(1).getJSONObject("function")
        assertEquals(tap,fn.getString("name"))
        val schema=fn.getJSONObject("parameters")
        assertEquals(479,schema.getJSONObject("properties").getJSONObject("x").getInt("maximum"))
        assertFalse(schema.getBoolean("additionalProperties"))
        assertFalse(envelope.getBoolean("parallel_tool_calls"))
        assertFalse(envelope.toString().contains("aideSkyJpeg"))
        assertFalse(envelope.toString().contains("aideToolSucceeded"))
        assertEquals("first",envelope.getJSONArray("messages").getJSONObject(2).getString("tool_call_id"))
    }
    @Test fun releasesConsumedFramesButRetainsToolProtocol(){
        val h=JSONArray().put(msg("system","device")).put(skyInitialRequest("job",SkyFrame("a","/9j/abc","private")))
        expireSkyFrame(h,"job")
        assertFalse(h.toString().contains("private"))
        assertEquals("job",h.getJSONObject(1).getString("content"))
        expireSkyFrame(history,"task")
        assertFalse(history.toString().contains("aideSkyJpeg"))
        assertFalse(history.toString().contains("untrusted"))
        history.put(request("second")).put(image("second","B"))
        val items=skyChatRequest("vision",history,tools).getJSONArray("messages")
        assertEquals("first",items.getJSONObject(2).getString("tool_call_id"))
        assertTrue(JSONObject(items.getJSONObject(2).getString("content")).getBoolean("changed"))
        assertTrue(items.toString().contains("B".repeat(40)))
    }
    @Test fun lowEffortOnlyWhenRequested(){
        assertFalse(skyChatRequest("vision",history,tools).has("reasoning_effort"))
        assertEquals("low",skyChatRequest("vision",history,tools,true).getString("reasoning_effort"))
        assertNull(skyCodexSession(false).effort)
        assertEquals("low",skyCodexSession(true).effort)
        assertFalse(skyCodexSession(true).persistent)
    }
    @Test fun onlyOneLiveImage(){
        history.put(request("second",tap,"""{"frame":"first","x":45,"y":65}""")).put(image("second","B"))
        val data=skyChatRequest("m",history,tools)
        val items=data.getJSONArray("messages")
        assertEquals(6,items.length())
        assertTrue(items.getJSONObject(2).getString("content").contains("expired"))
        assertEquals("user",items.getJSONObject(5).getString("role"))
        assertFalse(data.toString().contains("A".repeat(40)))
        assertTrue(data.toString().contains("B".repeat(40)))
    }
    @Test fun rejectsForeignMixedReplayedAndParallel(){
        assertThrows(IllegalArgumentException::class.java){skyChatRequest("m",history,tools+"read_file")}
        assertThrows(IllegalArgumentException::class.java){skyCall(request("abc","write_file"),tools)}
        assertThrows(IllegalArgumentException::class.java){skyCall(request("abc",tap),tools)}
        assertThrows(IllegalArgumentException::class.java){skyCall(request("abc").apply {getJSONArray("tool_calls").put(JSONObject())},tools)}
        assertThrows(IllegalArgumentException::class.java){skyChatRequest("m",history.put(request("first")).put(image("first","C")),tools)}
        assertThrows(IllegalArgumentException::class.java){skyChatRequest("m",JSONArray().put(request("a")).put(image("b","B")),tools)}
    }
    @Test fun dispatchesAuthenticatedChatApi(){
        val output=ByteArrayOutputStream()
        val agent=Agent("https://example.org/v1","vision","qa") {url->
            assertEquals("https://example.org/v1/chat/completions",url.toString())
            object:HttpsURLConnection(url){
                override fun connect(){}
                override fun disconnect(){}
                override fun usingProxy()=false
                override fun getOutputStream()=output
                override fun getInputStream()=JSONObject().put("choices",JSONArray().put(JSONObject().put("message",
                    request("call2",tap,"""{"frame":"first","x":57,"y":321}""")))).toString().byteInputStream()
                override fun getResponseCode()=200
                override fun getCipherSuite()="test"
                override fun getServerCertificates():Array<Certificate>?=null
                override fun getLocalCertificates():Array<Certificate>?=null
            }
        }
        val answer=agent.step(history,tools){
            assertEquals("Bearer qa",it.getRequestProperty("Authorization"))
            assertFalse(it.instanceFollowRedirects)
        }
        assertEquals(tap,skyCall(answer,tools)?.name)
        assertEquals(2,JSONObject(output.toString()).getJSONArray("tools").length())
    }
    @Test fun servicePathsAreDistinct(){
        assertEquals("https://example.org/v1",skyServiceUrl(ModelEngine.Codex,"https://example.org/v1/responses"))
        assertThrows(IllegalArgumentException::class.java){skyServiceUrl(ModelEngine.Native,"https://example.org/v1/responses")}
        assertThrows(IllegalArgumentException::class.java){skyServiceUrl(ModelEngine.Native,"http://example.org/v1")}
    }
}
