package com.alky.aide

import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TurnGuidanceTest {
    @Test fun steeringSupersedesInferenceAndOrdersUserMessages()=runBlocking {
        val guide=TurnGuidance()
        val history=JSONArray().put(msg("user","initial"))
        val started=CompletableDeferred<Unit>()
        val request=async {
            guide.infer(history){started.complete(Unit);awaitCancellation()}
        }
        withTimeout(3000){started.await()}
        assertFalse(guide.insert("   "))
        assertTrue(guide.insert("one"))
        assertTrue(guide.insert("two"))
        assertNull(withTimeout(3000){request.await()})
        assertNull(guide.infer(history){error("do not start stale inference")})
        guide.applyTo(history)
        guide.applyTo(history)
        assertEquals(3,history.length())
        assertTrue(history.getJSONObject(1).getString("content").endsWith("one"))
        assertTrue(history.getJSONObject(2).getString("content").endsWith("two"))
        assertEquals("ok",guide.infer(history){msg("assistant","ok")}?.getString("content"))
        guide.close()
        assertFalse(guide.insert("late"))
    }

    @Test fun cancellationIsNotAUserCorrection()=runBlocking {
        val guide=TurnGuidance()
        val started=CompletableDeferred<Unit>()
        val job=launch {
            guide.infer(JSONArray()){started.complete(Unit);awaitCancellation()}
            fail("parent cancellation must propagate")
        }
        withTimeout(3000){started.await()}
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertFalse(guide.changed)
    }
}
