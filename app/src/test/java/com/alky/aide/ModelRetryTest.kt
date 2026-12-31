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
