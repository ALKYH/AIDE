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
    private class Reply(url:URL, val body:String="""{"choices":[{"message":{"role":"assistant","content":"ok"}}]}""",val status:Int=200):HttpsURLConnection(url) {
        val request=ByteArrayOutputStream()
        override fun getOutputStream()=request
        override fun getResponseCode()=status
        override fun getInputStream()=body.byteInputStream()
        override fun getCipherSuite()="test"
        override fun getServerCertificates():Array<Certificate>?=null
        override fun getLocalCertificates():Array<Certificate>?=null
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy()=false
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
}
