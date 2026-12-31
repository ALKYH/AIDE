package com.alky.aide

import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ModelRetryTest {
    @Test fun exponentialAndDefaultBudget()=runBlocking {
        var calls=0
        val waits=mutableListOf<Long>()
        val value=ModelRetry.request(wait={waits.add(it)}) { index->
            calls++
            if(index==0)throw SocketTimeoutException()
            if(index<5)throw ModelRetry.Status(503,null)
            "ok"
        }
        assertEquals(6,calls)
        assertEquals("ok",value)
        assertEquals(listOf(500L,1000L,2000L,4000L,8000L),waits)
    }

    @Test fun permanentErrorsAndRetryAfter()=runBlocking {
        for(e in listOf(ModelRetry.Status(429,"90"),ModelRetry.Status(401,null),
            ModelRetry.Status(400,null),SSLHandshakeException("bad cert"),CancellationException())){
            var count=0
            val error=runCatching { ModelRetry.request(wait={fail()}) { count++;throw e } }.exceptionOrNull()
            assertSame(e,error)
            assertEquals(1,count)
        }
        val waits=mutableListOf<Long>()
        var count=0
        val e=runCatching {
            ModelRetry.request(2,{waits.add(it)}){count++;throw ModelRetry.Status(429,"3")}
        }.exceptionOrNull()
        assertTrue(e is ModelRetry.Status)
        assertEquals(listOf(3000L,3000L),waits)
        assertEquals(3,count)
        assertEquals(5000L,ModelRetry.after("Thu, 01 Jan 1970 00:00:05 GMT",0L))
        assertEquals(5,ModelRetry.count("garbage"))
        assertEquals(0,ModelRetry.count("0"))
    }

    @Test fun codexRetriesOnlyTheCurrentResponsesRequest(){
        val attempts=java.util.concurrent.CopyOnWriteArrayList<String>()
        val loopback=java.net.InetAddress.getByName("127.0.0.1")
        val provider=com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(loopback,0),0)
        provider.createContext("/responses"){http->
            http.use {
                attempts+=http.requestBody.bufferedReader().readText()
                val status=when(attempts.size){1->429;2->503;3->200;else->401}
                val body=if(status==200)"accepted" else "error"
                http.sendResponseHeaders(status,body.length.toLong())
                http.responseBody.write(body.toByteArray())
            }
        }
        provider.start()
        try {
            CodexRequestTransport("http://127.0.0.1:"+provider.address.port,"",null).use { transport->
                fun send():Int {
                    val request=java.net.URL(transport.url+"/responses").openConnection() as java.net.HttpURLConnection
                    try {
                        request.doOutput=true
                        request.readTimeout=12000
                        request.setRequestProperty("Authorization","Bearer "+transport.capability)
                        request.outputStream.use {it.write("{}".toByteArray())}
                        if(request.responseCode==200)assertEquals("accepted",request.inputStream.bufferedReader().readText())
                        return request.responseCode
                    }finally {request.disconnect()}
                }
                assertEquals(200,send())
                assertEquals(listOf("{}","{}","{}"),attempts)
                assertEquals(401,send())
                assertEquals(4,attempts.size)
            }
        }finally{provider.stop(0)}
    }

    @Test fun responsesRetryOnlyAnExplicitFirstRejectionWithoutConsumingEvents(){
        fun status(body:String):Int? {
            val source=okio.Buffer().writeUtf8(body)
            val code=firstResponsesRejection(source)
            assertEquals(body,source.readUtf8())
            return code
        }
        val rejected="event: error\r\ndata: {\"type\":\"error\",\"code\":\"rate_limit_exceeded\"}\r\n\r\n"
        val failed="data: {\"type\":\"response.failed\",\"response\":{\"status\":\"failed\",\"error\":{\"code\":\"server_error\"},\"output\":[]}}\n\n"
        assertEquals(429,status(rejected))
        assertEquals(503,status(failed))
        assertNull(status(failed.replace("[]","[{\"type\":\"function_call\"}]")))
        assertNull(status(failed.replace("\"status\"","\"usage\":{},\"status\"")))
        assertNull(status("event: response.created\ndata: {}\n\n"+rejected))
        assertNull(status("data: {\"type\":\"response.output_text.delta\",\"delta\":\"x\"}\n\n"+failed))
        assertNull(status(rejected.replace("rate_limit_exceeded","invalid_api_key")))
        assertNull(status(rejected.trimEnd()))
        assertNull(status("data: "+"a".repeat(18000)+"\n\n"+failed))
    }

    @Test fun codexRelayPreservesTheStartedStreamEvenWhenItLaterFails(){
        val calls=java.util.concurrent.atomic.AtomicInteger()
        val server=com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1",0),0)
        val rejected="event: error\ndata: {\"type\":\"error\",\"code\":\"overloaded_error\"}\n\n"
        val delivered="event: response.created\ndata: {\"type\":\"response.created\"}\n\n"+rejected
        server.createContext("/responses"){exchange->
            exchange.use {
                exchange.requestBody.readBytes()
                val data=if(calls.incrementAndGet()==1)rejected else delivered
                exchange.responseHeaders.add("Content-Type","text/event-stream; charset=utf-8")
                exchange.sendResponseHeaders(200,data.length.toLong())
                exchange.responseBody.write(data.toByteArray())
            }
        }
        server.start()
        try{
            CodexRequestTransport("http://127.0.0.1:"+server.address.port,"",null).use { transport->
                val request=java.net.URI(transport.url+"/responses").toURL().openConnection() as java.net.HttpURLConnection
                try{
                    request.doOutput=true
                    request.readTimeout=12000
                    request.setRequestProperty("Authorization","Bearer "+transport.capability)
                    request.outputStream.use {it.write("{}".toByteArray())}
                    assertEquals(delivered,request.inputStream.bufferedReader().use {it.readText()})
                }finally{request.disconnect()}
                assertEquals(2,calls.get())
            }
        }finally{server.stop(0)}
    }

    @Test fun cancellationDuringBackoffStopsImmediately()=runBlocking {
        var calls=0
        val started=CompletableDeferred<Unit>()
        val job=launch {
            ModelRetry.request(wait={started.complete(Unit);awaitCancellation()}){calls++;throw IOException()}
        }
        started.await()
        job.cancelAndJoin()
        assertEquals(1,calls)
    }
}
