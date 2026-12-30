package com.alky.aide

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class LocalSpeechTest {
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext
    private val model=LocalSpeechModel
    private suspend fun awaitTransfer()=withTimeout(60_000){
        while(withContext(Dispatchers.Main){model.progress!=null})delay(100)
    }

    // Opt in on an empty emulator with cache/asr-engine.zip, cache/asr-model.zip and a 16 kHz mono PCM16 Mandarin fixture.
    @Test fun verifyAndTranscribeOffline()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineAsr")=="1")
        assumeTrue(!model.installed(ctx))
        val engine=File(ctx.cacheDir,"asr-engine.zip")
        val archive=File(ctx.cacheDir,"asr-model.zip")
        val pcm=File(ctx.cacheDir,"asr-test.pcm")
        check(pcm.isFile && archive.isFile && engine.isFile)
        val mode=model.mode(ctx)
        try {
            model.select(ctx,SpeechMode.Offline)
            assertNull(SpeechOptions(ctx).preferred)
            // A language model ZIP is not a valid native runtime. Reject before extraction.
            withContext(Dispatchers.Main){model.importEngine(ctx,Uri.fromFile(archive))}
            awaitTransfer()
            assertFalse(VoskRuntime.installed(ctx))
            withContext(Dispatchers.Main){model.importEngine(ctx,Uri.fromFile(engine))}
            awaitTransfer()
            assertTrue(model.notice,VoskRuntime.installed(ctx))
            assertFalse(model.installed(ctx))
            withContext(Dispatchers.Main){model.deploy(ctx,Uri.fromFile(pcm))}
            awaitTransfer()
            assertTrue(model.notice,model.notice.contains("校验失败"))
            assertFalse(model.installed(ctx))
            withContext(Dispatchers.Main){model.deploy(ctx,Uri.fromFile(archive));model.cancel()}
            awaitTransfer()
            assertFalse(model.installed(ctx))
            withContext(Dispatchers.Main){model.deploy(ctx,Uri.fromFile(archive))}
            awaitTransfer()
            assertTrue(model.notice,model.installed(ctx))
            assertEquals(SpeechEngine.Vosk,SpeechOptions(ctx).preferred)
            assertFalse(SpeechOptions(ctx).system)
            model.select(ctx,SpeechMode.Auto)
            assertEquals(SpeechEngine.Vosk,SpeechOptions(ctx).preferred)
            repeat(2){
                val result=model.useModel(ctx){loaded->
                    pcm.inputStream().use {input->
                        decodeSpeech(loaded,{input.read(it).coerceAtLeast(0)}){}
                    }
                }
                val expected=InstrumentationRegistry.getArguments().getString("asrExpected")
                if(expected!=null)assertEquals(expected,result)
                assertTrue(result,result.any {it in '一'..'龥'})
            }
        }finally {
            model.select(ctx,mode)
            withContext(Dispatchers.Main){model.remove(ctx)}
            awaitTransfer()
            assertFalse(model.installed(ctx))
            assertFalse(VoskRuntime.installed(ctx))
        }
    }
}
