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

class CompletionTransportTest {
    @Test fun bothProtocolsAreIsolatedAndCancellable()=runBlocking {
        val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val host=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val tls=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val client=OkHttpClient.Builder().sslSocketFactory(tls.sslSocketFactory(),tls.trustManager).build()
        MockWebServer().use {server->
            server.useHttps(host.sslSocketFactory(),false)
            server.start()
            val url=server.url("/v1").toString()
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"运行测试"}}]}"""))
            assertEquals("运行测试",requestCompletion(url,"fixture","test",ModelEngine.Native,CompletionQuery("运行",null),client))
            val native=server.takeRequest()
            assertEquals("/v1/chat/completions",native.path)
            val body=JSONObject(native.body.readUtf8())
            assertFalse(body.has("tools"))
            assertTrue(body.getJSONArray("messages").getJSONObject(1).getString("content").contains("运行"))

            server.enqueue(MockResponse().setHeader("Content-Type","text/event-stream").setBody(
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"查看报告\"}\n\ndata: [DONE]\n\n"))
            val follow=CompletionQuery("",CompletedTurn("运行测试","通过"))
            assertEquals("查看报告",requestCompletion(url,"fixture","",ModelEngine.Codex,follow,client))
            val codex=server.takeRequest()
            assertEquals("/v1/responses",codex.path)
            val request=JSONObject(codex.body.readUtf8())
            assertFalse(request.getBoolean("store"))
            assertFalse(request.has("tools"))
            assertEquals("通过",JSONObject(request.getString("input")).getString("result"))

            server.enqueue(MockResponse().setBody("old").setBodyDelay(2,TimeUnit.SECONDS))
            val pending=launch(start=CoroutineStart.UNDISPATCHED) {
                requestCompletion(url,"fixture","",ModelEngine.Native,CompletionQuery("修改",null),client)
                fail("Cancelled edit returned an obsolete result")
            }
            assertNotNull(server.takeRequest(2,TimeUnit.SECONDS))
            pending.cancelAndJoin()
            withTimeout(1500){while(client.dispatcher.runningCallsCount()!=0)delay(20)}
            assertEquals(3,server.requestCount)
        }
    }
}
