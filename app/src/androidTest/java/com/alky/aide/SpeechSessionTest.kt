package com.alky.aide

import android.os.Bundle
import android.speech.SpeechRecognizer
import org.junit.Assert.*
import org.junit.Test

class SpeechSessionTest {
    private fun result(vararg alternatives:String)=Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,arrayListOf(*alternatives))
    }

    @Test fun partialResultsAreReplacedAndFinalIsDeliveredOnce(){
        val edits=mutableListOf<String>()
        val session=SpeechSession(edits::add)
        session.onReadyForSpeech(null)
        session.onPartialResults(result("检查"))
        session.onPartialResults(result("检查代码"))
        assertEquals("检查代码",session.preview)
        assertTrue(edits.isEmpty())
        session.finish()
        session.onBeginningOfSpeech()
        assertEquals(SpeechPhase.Finishing,session.phase)
        session.onResults(result(" ","检查代码。","其他候选"))
        session.onResults(result("重复"))
        session.onError(SpeechRecognizer.ERROR_CLIENT)
        assertEquals(listOf("检查代码。"),edits)
        assertEquals(SpeechPhase.Closed,session.phase)
    }

    @Test fun cancellationAndFailureDiscardLateResults(){
        val edits=mutableListOf<String>()
        for(action in listOf<(SpeechSession)->Unit>(
            {it.close()},{it.timeout()},{it.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)},
            {it.onResults(result("  "))},{it.onEndOfSpeech();it.timeout()})){
            val session=SpeechSession(edits::add)
            session.onPartialResults(result("请运行"))
            action(session)
            assertFalse(session.active)
            session.onResults(result("运行项目"))
            session.onReadyForSpeech(null)
            assertFalse(session.active)
        }
        assertTrue(edits.isEmpty())
    }

    @Test fun partialWithoutReadyAllowsManualFinishButNeverCommitsOnError(){
        val edits=mutableListOf<String>()
        val session=SpeechSession(edits::add)
        session.onPartialResults(result("测试"))
        session.onPartialResults(result(""))
        assertEquals(SpeechPhase.Listening,session.phase)
        assertEquals("测试",session.preview)
        session.finish()
        assertEquals(SpeechPhase.Finishing,session.phase)
        session.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertTrue(edits.isEmpty())
    }

    @Test fun rejectedEditReportsAnError(){
        val session=SpeechSession {false}
        session.onResults(result("这段内容太长"))
        assertEquals(SpeechPhase.Failed,session.phase)
        assertTrue(session.error.contains("上限"))
    }
}
