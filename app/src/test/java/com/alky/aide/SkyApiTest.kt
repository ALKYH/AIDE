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
    private val observe=SkyTool.Observe.wire
    private val tap=SkyTool.Tap.wire
    private val tools=setOf(observe,tap)
    private fun request(id:String,name:String=observe,args:String="{}")=
        JSONObject().put("role","assistant").put("content",JSONObject.NULL)
            .put("tool_calls",JSONArray().put(JSONObject().put("id",id).put("type","function")
                .put("function",JSONObject().put("name",name).put("arguments",args))))
    private fun image(id:String,c:String)=SkyReceipt("",SkyFrame(id,"/9j/"+c.repeat(48),"untrusted"),true).toolResult(id)
    private val history=JSONArray().put(msg("user","Tap one")).put(request("first")).put(image("first","A"))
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
