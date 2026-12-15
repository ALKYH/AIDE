package com.alky.aide

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.*

internal enum class SpeechPhase { Starting, Listening, Finishing, Failed, Closed }

internal fun speechError(code:Int)=when(code) {
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "无法使用麦克风，请检查 AIDE 和系统语音服务的录音权限。"
    SpeechRecognizer.ERROR_NO_MATCH,SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没听清，请靠近麦克风再说一次。"
    SpeechRecognizer.ERROR_AUDIO -> "无法录音，请检查系统麦克风开关和其他录音应用。"
    SpeechRecognizer.ERROR_NETWORK,SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音服务连接失败，请检查网络。"
    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
        "当前服务无法识别普通话，请检查中文语音包。"
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "语音服务正忙，请稍后再试。"
    else -> "语音服务不可用，请检查系统的语音输入设置。"
}

// One listener per attempt. Invalidate it before calling into a provider that may deliver late events.
internal class SpeechSession(private val accept:(String)->Boolean):RecognitionListener {
    var phase by mutableStateOf(SpeechPhase.Starting)
        private set
    var preview by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    private var recognizer:SpeechRecognizer?=null
    val active get()=phase!=SpeechPhase.Closed && phase!=SpeechPhase.Failed

    fun start(context:Context,local:Boolean) {
        if(!active || recognizer!=null)return
        try {
            val engine=if(local && Build.VERSION.SDK_INT>=31)SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                else SpeechRecognizer.createSpeechRecognizer(context)
            recognizer=engine
            engine.setRecognitionListener(this)
            engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE,"zh-CN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1)
            })
        }catch(_:SecurityException){onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)}
        catch(_:RuntimeException){onError(SpeechRecognizer.ERROR_CLIENT)}
    }

    fun finish(){
        if(phase!=SpeechPhase.Listening)return
        phase=SpeechPhase.Finishing
        try {recognizer?.stopListening()}catch(_:RuntimeException){onError(SpeechRecognizer.ERROR_CLIENT)}
    }

    fun close(){
        phase=SpeechPhase.Closed
        val engine=recognizer ?: return
        recognizer=null
        runCatching {engine.cancel()}
        runCatching {engine.destroy()}
    }

    fun timeout(){
        if(active)fail(if(phase==SpeechPhase.Starting)"语音服务启动超时，请重试或检查系统语音输入设置。"
            else "等待识别结果超时，请重试。")
    }

    private fun fail(message:String){
        close()
        error=message
        phase=SpeechPhase.Failed
    }

    private fun candidate(data:Bundle?)=data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        ?.firstOrNull {it.isNotBlank()}?.trim().orEmpty()

    override fun onReadyForSpeech(params:Bundle?){
        if(phase==SpeechPhase.Starting)phase=SpeechPhase.Listening
    }
    override fun onBeginningOfSpeech()=onReadyForSpeech(null)
    override fun onEndOfSpeech(){if(active)phase=SpeechPhase.Finishing}
    override fun onPartialResults(partialResults:Bundle?){
        if(active)preview=candidate(partialResults)
    }
    override fun onResults(results:Bundle?){
        if(!active)return
        val text=candidate(results)
        if(text.isBlank())return onError(SpeechRecognizer.ERROR_NO_MATCH)
        close()
        if(!accept(text))fail("听写内容超出输入上限，请缩短后重试。")
    }
    override fun onError(error:Int){if(active)fail(speechError(error))}
    override fun onRmsChanged(rmsdB:Float){}
    override fun onBufferReceived(buffer:ByteArray?){}
    override fun onEvent(eventType:Int,params:Bundle?){}
}
