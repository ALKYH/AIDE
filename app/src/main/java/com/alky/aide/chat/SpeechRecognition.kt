package com.alky.aide

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.*

internal enum class SpeechEngine(val title:String){
    Vosk("本地识别 · Vosk"), Device("设备端识别"), System("系统识别")
}

// Android may advertise an on-device provider whose service cannot bind or lacks zh-CN.
// Back off automatic attempts only. The user can still explicitly retry the device service.
private var deviceRetryAt=0L
internal class SpeechOptions(context:Context){
    val mode=LocalSpeechModel.mode(context)
    val installed=LocalSpeechModel.installed(context)
    val system=mode!=SpeechMode.Offline &&
        runCatching {SpeechRecognizer.isRecognitionAvailable(context)}.getOrDefault(false)
    val device=mode==SpeechMode.Auto && Build.VERSION.SDK_INT>=31 &&
        runCatching {SpeechRecognizer.isOnDeviceRecognitionAvailable(context)}.getOrDefault(false)
    val preferred=when {
        installed && mode!=SpeechMode.System -> SpeechEngine.Vosk
        device && (!system || SystemClock.elapsedRealtime()>=deviceRetryAt) -> SpeechEngine.Device
        system -> SpeechEngine.System
        else -> null
    }
}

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
    // Service windows must receive transitions even when there is no Compose frame clock.
    private val phaseState=MutableStateFlow(SpeechPhase.Starting)
    private val previewState=MutableStateFlow("")
    val phases=phaseState.asStateFlow()
    val previews=previewState.asStateFlow()
    var phase:SpeechPhase
        get()=phaseState.value
        private set(value){phaseState.value=value}
    var preview:String
        get()=previewState.value
        private set(value){previewState.value=value}
    var error=""
        private set
    private var recognizer:SpeechRecognizer?=null
    val active get()=phase!=SpeechPhase.Closed && phase!=SpeechPhase.Failed

    private var offline:OfflineDictation?=null
    private var job:Job?=null
    private var provider:SpeechEngine?=null

    fun start(context:Context,source:SpeechEngine) {
        if(!active || provider!=null)return
        provider=source
        if(source==SpeechEngine.Vosk){
            val dictation=OfflineDictation()
            offline=dictation
            job=CoroutineScope(Dispatchers.Main).launch {
                try {
                    val text=dictation.listen(context.applicationContext,{onReadyForSpeech(null)}){if(active)preview=it}
                    if(active)deliver(text)
                }catch(e:CancellationException){throw e}
                catch(_:SecurityException){onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)}
                catch(e:IllegalStateException){if(active)fail(e.message ?: "无法录音。")}
                catch(_:LinkageError){if(active)fail("当前设备无法加载本地语音引擎。")}
                catch(_:Exception){if(active)fail("本地识别失败，请检查录音设备或重新部署模型。")}
            }
            return
        }
        try {
            val engine=if(source==SpeechEngine.Device && Build.VERSION.SDK_INT>=31)SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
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
        offline?.finishing=true
        try {recognizer?.stopListening()}catch(_:RuntimeException){onError(SpeechRecognizer.ERROR_CLIENT)}
    }

    fun close(){
        phase=SpeechPhase.Closed
        job?.cancel()
        job=null
        offline=null
        val engine=recognizer ?: return
        recognizer=null
        runCatching {engine.cancel()}
        runCatching {engine.destroy()}
    }

    fun timeout(){
        if(!active)return
        if(phase!=SpeechPhase.Starting)return fail("等待识别结果超时，请重试。")
        if(provider==SpeechEngine.Device)deviceRetryAt=SystemClock.elapsedRealtime()+120_000
        fail(when(provider){
            SpeechEngine.Device -> "设备端服务未响应，请部署本地模型或切换识别服务。"
            SpeechEngine.Vosk -> "本地语音模型加载超时，请重试。"
            else -> "系统服务未响应，请检查语音输入设置或部署本地模型。"
        })
    }

    private fun fail(message:String){
        close()
        error=message
        phase=SpeechPhase.Failed
    }

    private fun candidate(data:Bundle?)=data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        ?.firstOrNull {it.isNotBlank()}?.trim().orEmpty()

    override fun onReadyForSpeech(params:Bundle?){
        if(phase==SpeechPhase.Starting){
            if(provider==SpeechEngine.Device)deviceRetryAt=0L
            phase=SpeechPhase.Listening
        }
    }
    override fun onBeginningOfSpeech()=onReadyForSpeech(null)
    override fun onEndOfSpeech(){if(active)phase=SpeechPhase.Finishing}
    override fun onPartialResults(partialResults:Bundle?){
        if(!active)return
        val text=candidate(partialResults)
        if(text.isNotBlank()){
            onReadyForSpeech(null)
            preview=text
        }
    }
    override fun onResults(results:Bundle?){
        if(!active)return
        deliver(candidate(results))
    }
    private fun deliver(text:String){
        if(text.isBlank())return onError(SpeechRecognizer.ERROR_NO_MATCH)
        close()
        if(!accept(text))fail("听写内容超出输入上限，请缩短后重试。")
    }
    override fun onError(error:Int){
        if(!active)return
        if(provider==SpeechEngine.Device && (error==SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
            error==SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
            (phase==SpeechPhase.Starting && error==SpeechRecognizer.ERROR_CLIENT)))
            deviceRetryAt=SystemClock.elapsedRealtime()+120_000
        fail(speechError(error))
    }
    override fun onRmsChanged(rmsdB:Float){}
    override fun onBufferReceived(buffer:ByteArray?){}
    override fun onEvent(eventType:Int,params:Bundle?){}
}
