package com.alky.aide

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class RequestCacheTest {
    @Test fun isolationReplacementAndClearing() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        assumeTrue(Build.HARDWARE=="ranchu" &&
            InstrumentationRegistry.getArguments().getString("cacheProbe")=="yes")
        val ctx=instrumentation.targetContext
        val prefs=ctx.getSharedPreferences("studio",0)
        check(!prefs.contains("chat") && !prefs.contains("url"))
        val a=requestSlot("default","first")
        val b=requestSlot("default","second")
        val c=requestSlot("other","first")
        val first=RequestRecorder(ctx,a,ModelEngine.Native)
        val second=RequestRecorder(ctx,b,ModelEngine.Codex)
        val body="""{"messages":[{"role":"user","content":"fixture-only"}]}""".toByteArray()
        val usage=ContextUsage(100,parts=TokenParts(25,40,30,5),cacheReported=true)
        runBlocking {
            val late=checkNotNull(first.sent("old request".toByteArray(),""))
            checkNotNull(first.sent(body,""))(usage)
            late(ContextUsage(999))
            val response=checkNotNull(second.sent(body,""))
            val request=checkNotNull(LastRequests.load(ctx,a))
            assertArrayEquals(body,request.bytes)
            assertEquals(usage,request.usage)
            assertFalse(File(ctx.cacheDir,"context-requests/$a").readBytes().decodeToString().contains("fixture-only"))
            assertNull(LastRequests.load(ctx,c))
            assertNull(LastRequests.load(ctx,b)?.usage)
            LastRequests.clear(ctx,b)
            response(usage)
            assertNull(LastRequests.load(ctx,b))
            assertEquals(request.id,LastRequests.load(ctx,a)?.id)
            prefs.edit().putString(recordContextKey,"关").commit()
            LastRequests.clear(ctx)
            assertNull(first.sent(body,""))
            assertNull(LastRequests.load(ctx,a))
            prefs.edit().remove(recordContextKey).commit()
            assertNull(LastRequests.load(ctx,a))
        }
    }
}
