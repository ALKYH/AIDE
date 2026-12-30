package com.alky.aide

import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

/** TLS fixture, intentionally not a real credential or a network server. */
class RuntimeBridgeTest {
    private val key="x".repeat(40)
    private val shell="y".repeat(40)
    private val project=BridgeProject("abc","Demo",listOf("check"),true)
    private fun info()=MockResponse().setBody("""{"name":"Demo","project":"abc","tasks":["check"],"terminal":true}""")
    private fun local(test:suspend (MockWebServer,BridgeRuntime)->Unit)=runBlocking {
        val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val host=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val client=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val http=OkHttpClient.Builder().sslSocketFactory(client.sslSocketFactory(),client.trustManager).build()
        MockWebServer().use {server->
            server.useHttps(host.sslSocketFactory(),false)
            server.start()
            val api=BridgeRuntime(server.url("/").toString(),key,http)
            withTimeout(18000){test(server,api)}
        }
    }

    @Test fun manualTaskPollsOnceAndOnlyAfterFreshInfo()=local {server,api->
        assertTrue(runCatching {api.runTask(project,"unknown"){}}.isFailure)
        assertEquals(0,server.requestCount)
        server.enqueue(info())
        server.enqueue(MockResponse().setBody("""{"state":"running","text":"starting"}"""))
        server.enqueue(MockResponse().setBody("""{"state":"done","text":"complete"}"""))
        val log=mutableListOf<String>()
        api.runTask(project,"check"){log+=it}
        assertEquals(listOf("starting","complete"),log)
        val info=server.takeRequest()
        assertEquals("/v1/info",info.path)
        assertEquals("Bearer "+key,info.getHeader("Authorization"))
        val call=server.takeRequest()
        assertEquals("/v1/task",call.path)
        val request=JSONObject(call.body.readUtf8())
        assertEquals("check",request.getString("task"))
        val poll=server.takeRequest()
        assertEquals("/v1/poll",poll.path)
        assertEquals(request.getString("id"),JSONObject(poll.body.readUtf8()).getString("id"))
        assertEquals(3,server.requestCount)
    }

    @Test fun cancellationNotifiesHostAndNoRedirectReplaysAuthorization()=local {server,api->
        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location",server.url("/v1/other")))
        assertTrue(runCatching {api.connect()}.isFailure)
        assertEquals(1,server.requestCount)
        server.takeRequest()
        server.enqueue(info())
        server.enqueue(MockResponse().setBody("""{"state":"running","text":"started"}"""))
        server.enqueue(MockResponse().setBody("""{"state":"stopped"}"""))
        coroutineScope{
            val arrived=CompletableDeferred<Unit>()
            val job=launch{api.runTask(project,"check"){arrived.complete(Unit)}}
            arrived.await()
            job.cancelAndJoin()
        }
        server.takeRequest()
        val started=server.takeRequest()
        val stopped=checkNotNull(server.takeRequest(3,TimeUnit.SECONDS))
        assertEquals("/v1/cancel",stopped.path)
        assertEquals(JSONObject(started.body.readUtf8()).getString("id"),JSONObject(stopped.body.readUtf8()).getString("id"))
    }

    @Test fun terminalRequiresSeparateConsentAndClosesAfterOutput()=local {server,api->
        val channel=Channel<String>(1)
        assertTrue(runCatching {api.terminal(project,key,channel,{},{})}.isFailure)
        assertEquals(0,server.requestCount)
        server.enqueue(info())
        server.enqueue(MockResponse().setBody("""{"id":"abcdefghijklmnopqrstuvwxyz123456"}"""))
        val encoded=Base64.encodeToString("终端输出".toByteArray(),Base64.NO_WRAP)
        server.enqueue(MockResponse().setBody(JSONObject().put("bytes",encoded).toString()))
        server.enqueue(MockResponse().setBody("""{"end":true}"""))
        server.enqueue(MockResponse().setBody("{}"))
        var log=""
        api.terminal(project,shell,channel,{}){log=it}
        assertEquals("终端输出",log)
        assertEquals(5,server.requestCount)
        val requests=List(5){server.takeRequest()}
        assertEquals("/v1/terminalClose",requests.last().path)
        requests.forEachIndexed {index,request->
            assertEquals("Bearer "+key,request.getHeader("Authorization"))
            assertEquals(index==1,request.body.readUtf8().contains(shell))
        }
    }
}
