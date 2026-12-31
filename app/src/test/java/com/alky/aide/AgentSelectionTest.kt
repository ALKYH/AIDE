package com.alky.aide

import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentSelectionTest {
    private open class Reply(url:URL, val body:String="""{"choices":[{"message":{"role":"assistant","content":"ok"}}]}""",val status:Int=200):HttpsURLConnection(url) {
        val request=ByteArrayOutputStream()
        override fun getOutputStream()=request
        override fun getResponseCode()=status
        override fun getErrorStream()=if(status>=400)body.byteInputStream() else null
        override fun getInputStream()=body.byteInputStream()
        override fun getCipherSuite()="test"
        override fun getServerCertificates():Array<Certificate>?=null
        override fun getLocalCertificates():Array<Certificate>?=null
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy()=false
    }
    @Test fun transientResponsesRecoverButAcceptedStreamsNeverReplay()=kotlinx.coroutines.runBlocking {
        val history=JSONArray().put(msg("user","hello"))
        var calls=0
        val agent=Agent("https://example.invalid","chosen",""){
            calls++
            if(calls==1)Reply(it,status=503) else Reply(it)
        }
        assertEquals("ok",agent.next(history,emptySet()).getString("content"))
        assertEquals(2,calls)
        val stream=Agent("https://example.invalid","chosen",""){
            calls++
            object:Reply(it){
                override fun getInputStream():java.io.ByteArrayInputStream=throw java.net.SocketException("closed")
            }
        }
        assertTrue(runCatching {stream.next(history,emptySet())}.isFailure)
        assertEquals(3,calls)
    }

    @Test fun nativeRequestAndNonStreamingResponseFeedVisibleConversation(){
        val sink=TokenInbox()
        val agent=Agent("https://example.invalid","chosen",""){Reply(it)}
        agent.pulses=TokenPulse(TokenFlow().also {it.inbox=sink})
        agent.step(JSONArray().put(msg("user","hello")),emptySet())
        val batch=TokenInbox.Batch()
        sink.drain(batch)
        assertEquals(5L,batch.up)
        assertEquals(2L,batch.down)
    }

    @Test fun bitsUseSerializedBodyRatherThanAnEstimatedStringLength(){
        val sink=TokenInbox(10)
        val reply="""{"choices":[{"message":{"role":"assistant","content":"中文"}}]}"""
        lateinit var response:Reply
        val agent=Agent("https://example.invalid","chosen",""){Reply(it,reply).also {wire->response=wire}}
        agent.pulses=TokenPulse(TokenFlow().also {it.inbox=sink})
        agent.step(JSONArray().put(msg("user","hi")),emptySet())
        val batch=TokenInbox.Batch()
        sink.drain(batch)
        assertEquals(32L*response.request.size(),batch.up)
        assertEquals(32L*reply.toByteArray().size,batch.down)
    }

    @Test fun discoverModelsUsesSameServiceAndKey() {
        val url=URL("https://example.invalid/proxy/v1/models?api-version=test")
        val reply=Reply(url,"""{"data":[{"id":"z","context_length":64000},{"id":"a"},{"id":"a"},{}]}""")
        val agent=Agent("https://example.invalid/proxy/v1/?api-version=test","","key") { target ->
            assertEquals(url.toString(),target.toString());reply
        }
        assertEquals(listOf("a","z"),agent.listModels())
        assertEquals(64000,agent.windows.getInt("z"))
        assertEquals("GET",reply.requestMethod)
        assertFalse(reply.instanceFollowRedirects)
        assertEquals("Bearer key",reply.getRequestProperty("Authorization"))
        assertEquals(0,reply.request.size())
    }
    @Test fun nativeMeterIncludesAReportedTruncationButIgnoresRejectedRequests(){
        val history=JSONArray().put(msg("user","count"))
        val meterLog=mutableListOf<TurnUsage>()
        val meter=TurnMeter(4096,meterLog::add)
        var reason="stop"
        val agent=Agent("https://example.invalid","chosen",""){url->
            Reply(url,"""{"choices":[{"finish_reason":"$reason","message":{"role":"assistant","content":"ok"}}],
                "usage":{"prompt_tokens":80,"completion_tokens":15,"prompt_tokens_details":{"cached_tokens":12}}}""",
                if(reason=="reject")401 else 200)
        }
        agent.reportUsage=meter::record
        agent.step(history,emptySet())
        reason="length"
        assertThrows(IllegalStateException::class.java){agent.step(history,emptySet())}
        reason="reject"
        assertThrows(IllegalArgumentException::class.java){agent.step(history,emptySet())}
        assertEquals(2,meterLog.size)
        assertEquals(TokenParts(136,24,30),meterLog.last().parts)
        assertEquals(95L,meterLog.last().last.used)
    }

    @Test fun connectionTestUsesChatRequestWithoutTools() {
        val url=URL("https://example.invalid/v1/chat/completions")
        val reply=Reply(url)
        val agent=Agent("https://example.invalid","chosen","") { target ->
            assertEquals(url.toString(),target.toString()); reply
        }
        agent.step(JSONArray().put(msg("user","Reply OK.")), emptySet())
        val payload=JSONObject(reply.request.toString("UTF-8"))
        assertEquals("chosen",payload.getString("model"))
        assertEquals(1,payload.getJSONArray("messages").length())
        assertFalse(payload.has("tools"))
        assertNull(reply.getRequestProperty("Authorization"))
    }
    @Test fun rejectInvalidEndpointBeforeOpeningConnection() {
        for(value in listOf("http://example.invalid/v1","https://key@example.invalid/v1","https:///v1","https://example.invalid/#secret")) {
            assertThrows(IllegalArgumentException::class.java) {
                Agent(value,"model","token") { error("unexpected connection") }.listModels()
            }
        }
        val endpoint="https://example.invalid/v1/chat/completions"
        val failure=assertThrows(IllegalArgumentException::class.java) {
            Agent(endpoint,"model","") { Reply(it,status=401) }.listModels()
        }
        assertTrue(failure.message!!.contains("401"))
    }
    @Test fun selectedModelAndToolsReachRequest() {
        val endpoint="https://example.invalid/v1/chat/completions"
        for((model,allowed) in listOf("model-a" to setOf("list_files","read_file","search_source","replace_at"),"model-b" to emptySet())) {
            val reply=Reply(URL(endpoint))
            val agent=Agent(endpoint,model,"test") {url->assertEquals(endpoint,url.toString());reply}
            assertEquals("ok",agent.step(JSONArray().put(msg("user","hello")),allowed).getString("content"))
            val payload=JSONObject(reply.request.toString("UTF-8"))
            assertEquals(model,payload.getString("model"))
            val tools=payload.optJSONArray("tools")
            val names=(0 until (tools?.length() ?: 0)).map { tools!!.getJSONObject(it).getJSONObject("function").getString("name") }
            assertEquals(allowed,names.toSet())
            assertEquals("Bearer test",reply.getRequestProperty("Authorization"))
        }
    }

    @Test fun onlyRejectedSchemaRetriesOnceWithoutExpandingPermissions(){
        val history=JSONArray().put(msg("user","read"))
        val before=history.toString()
        val scope=ProjectedTools(setOf("list_files","write_file"),denied="write_file")
        val wires=mutableListOf<Reply>()
        val agent=Agent("https://example.invalid","test",""){
            (if(wires.isEmpty())Reply(it,"invalid_function_parameters",422) else Reply(it)).also(wires::add)
        }
        agent.step(history,scope)
        assertEquals(2,wires.size)
        val names=wires.map {
            val tools=JSONObject(it.request.toString()).getJSONArray("tools")
            assertEquals(1,tools.length())
            tools.getJSONObject(0).getJSONObject("function").getString("name")
        }
        assertEquals(listOf("filesystem","list_files"),names)
        assertEquals(before,history.toString())
        for(code in listOf(400,429,503)){
            var count=0
            val failing=Agent("https://example.invalid","test",""){
                count++
                Reply(it,"invalid_function_parameters",code)
            }
            assertThrows(IllegalArgumentException::class.java){failing.step(history,scope)}
            assertEquals(if(code==400)2 else 1,count)
        }
    }
}
