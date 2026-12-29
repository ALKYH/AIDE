package com.alky.aide

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DeviceReadChannelTest {
    private class Link(val id:Int,var alive:Boolean=true)
    private class Service(scope:CoroutineScope,idle:Long=30){
        var connections=0
        val retired=mutableListOf<Int>()
        val released=CompletableDeferred<Unit>()
        val channel=DeviceReadChannel<Link>(scope,{it.alive},{
            retired.add(it.id)
            released.complete(Unit)
        },idleMillis=idle,retryMillis=1)
        suspend fun read(check:()->Unit={},op:(Link)->Int={it.id})=channel.read(check,{
            delay(1)
            Link(++connections)
        },op)
    }

    @Test fun concurrentReadsShareOneLinkUntilIdle()=runBlocking {
        val service=Service(this)
        val results=(1..32).map {async {service.read()}}.awaitAll()
        assertEquals(List(32){1},results)
        withTimeout(2_000){service.released.await()}
        assertEquals(listOf(1),service.retired)
        assertEquals(2,service.read())
    }

    @Test fun reconnectsDeadAndMidReadLinksButNeverLoops()=runBlocking {
        val service=Service(this)
        service.read {it.alive=false;it.id}
        assertEquals(2,service.read())
        assertEquals(3,service.read {if(it.id==2)throw DeviceDisconnected() else it.id})
        var calls=0
        val failure=runCatching {service.read {calls++;throw DeviceDisconnected()}}
        assertTrue(failure.exceptionOrNull() is DeviceDisconnected)
        assertEquals(2,calls)
        assertEquals(listOf(1,2,3,4),service.retired)
    }

    @Test fun fileErrorsAndPermissionFailuresAreNotRetried()=runBlocking {
        val service=Service(this)
        var calls=0
        val missing=runCatching {service.read {calls++;error("no such file")}}
        val denied=runCatching {service.read {calls++;throw SecurityException()}}
        assertEquals("no such file",missing.exceptionOrNull()?.message)
        assertTrue(denied.exceptionOrNull() is SecurityException)
        assertEquals(2,calls)
        assertEquals(1,service.connections)
    }

    @Test fun revocationPreventsReturningDataAndRetrying()=runBlocking {
        val service=Service(this)
        var allowed=true
        val auth={check(allowed)}
        val result=runCatching {service.read(auth){allowed=false;it.id}}
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        allowed=true
        val failure=runCatching {service.read(auth){allowed=false;throw DeviceDisconnected()}}
        assertFalse(failure.exceptionOrNull() is DeviceDisconnected)
        assertTrue(failure.exceptionOrNull() is IllegalStateException)
        assertEquals(1,service.connections)
    }

    @Test fun cancellationDoesNotBindAgain()=runBlocking {
        val service=Service(this)
        val job=launch {
            service.read {cancel();throw DeviceDisconnected()}
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1,service.connections)
        assertEquals(listOf(1),service.retired)
    }
}
