package com.alky.aide

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class InlineTransportTest {
    @Test fun streamAndCancelAreIsolatedFromConversation()=runBlocking {
        val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val host=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val tls=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val client=OkHttpClient.Builder().sslSocketFactory(tls.sslSocketFactory(),tls.trustManager).build()
        MockWebServer().use {server->
            server.useHttps(host.sslSocketFactory(),false)
            server.start()
            val uri=server.url("/v1").toString()
            val ctx=CodeContext("Main.kt","fun main() {\n    ","\n}",true,false)
            fun sse(data:String)=MockResponse().setHeader("Content-Type","text/event-stream").setBody(data)
            val lines=mutableListOf<String>()
            server.enqueue(sse("data: {\"choices\":[{\"delta\":{\"content\":\"go()\\n\"}}]}\n\n"+
                "data: {\"choices\":[{\"delta\":{\"content\":\"    done()\"},\"finish_reason\":\"stop\"}]}\n\n"))
            assertEquals("go()\n    done()",requestInlineCode(uri,"fixture","test",ModelEngine.Native,ctx,lines::add,client))
            assertEquals(listOf("go()"),lines)
            val native=server.takeRequest()
            assertEquals("/v1/chat/completions",native.path)
            val payload=JSONObject(native.body.readUtf8())
            assertFalse(payload.has("tools"))
            assertEquals(2,payload.getJSONArray("messages").length())
            assertTrue(payload.getJSONArray("messages").getJSONObject(1).getString("content").contains("    <CURSOR>\n}"))
            server.enqueue(sse("data: {\"type\":\"response.output_text.delta\",\"delta\":\"foo()\"}\n\ndata: [DONE]\n\n"))
            assertEquals("foo()",requestInlineCode(uri,"sample","",ModelEngine.Codex,ctx,{},client))
            val codex=server.takeRequest()
            assertEquals("/v1/responses",codex.path)
            assertFalse(JSONObject(codex.body.readUtf8()).getBoolean("store"))
            server.enqueue(sse("data: {\"choices\":[{\"delta\":{\"content\":\"x\"}}]}\n\n"))
            assertEquals("",requestInlineCode(uri,"fixture","",ModelEngine.Native,ctx,{},client))
            server.takeRequest()
            server.enqueue(sse("data: {\"choices\":[{\"delta\":{\"content\":\"never\"}}]}\n\n").setBodyDelay(3,TimeUnit.SECONDS))
            val pending=launch(start=CoroutineStart.UNDISPATCHED){
                requestInlineCode(uri,"fixture","",ModelEngine.Native,ctx,{},client)
                fail("Unexpected late completion")
            }
            assertNotNull(server.takeRequest(2,TimeUnit.SECONDS))
            pending.cancelAndJoin()
            withTimeout(1500){while(client.dispatcher.runningCallsCount()!=0)delay(15)}
            assertEquals(4,server.requestCount)
        }
    }
}
