package com.alky.aide

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

private const val rate=16_000
private val tokenGap=Regex("(?<=[\\u3400-\\u9fff])\\s+(?=[\\u3400-\\u9fff])")
private fun String.transcript(key:String)=JSONObject(this).optString(key).trim().replace(tokenGap,"")

// Speech-like energy can only pause, never submit a task. Require three voiced
// 20 ms windows, rejecting DC, single transients and high-frequency noise.
internal class SpeechOnset {
    private var noise=120.0
    private var voiced=0
    private var fired=false
    fun feed(pcm:ByteArray,count:Int):Boolean {
        if(fired || count<640)return false
        var power=0.0
        var crossings=0
        var previous=0
        for(i in 0 until 640 step 2){
            val value=(pcm[i].toInt() and 255) or (pcm[i+1].toInt() shl 8)
            if(i>0 && (value xor previous)<0)crossings++
            previous=value
            power+=value.toDouble()*value
        }
        val level=kotlin.math.sqrt(power/320)
        if(level>maxOf(380.0,noise*3.5) && crossings in 3..95)voiced++
        else {
            voiced=0
            noise=(noise*.96+level*.04).coerceAtMost(1600.0)
        }
        fired=voiced>=3
        return fired
    }
}

// Manual dictation uses 100 ms reads. Hands-free interruption uses 20 ms reads
// with the same decoder and microphone, including in the PCM integration test.
internal suspend fun decodeSpeech(model:Model,read:(ByteArray)->Int,onset:(suspend ()->Unit)?=null,partial:suspend (String)->Unit):String {
    Recognizer(model,rate.toFloat()).use {decoder->
        val gate=onset?.let {SpeechOnset()}
        val pcm=ByteArray(if(gate==null)rate/5 else 640)
        var previous=""
        while(true){
            currentCoroutineContext().ensureActive()
            val count=read(pcm)
            if(count==0)break
            check(count>0){"录音中断，请检查麦克风后重试。"}
            if(gate?.feed(pcm,count)==true)onset()
            if(decoder.acceptWaveForm(pcm,count)){
                val text=decoder.result.transcript("text")
                if(text.isNotBlank())return text
            }else{
                val text=decoder.partialResult.transcript("partial")
                if(text.isNotBlank() && text!=previous){
                    previous=text
                    partial(text)
                }
            }
        }
        return decoder.finalResult.transcript("text")
    }
}

internal class OfflineDictation(private val onset:(suspend ()->Unit)?=null) {
    @Volatile var finishing=false

    @SuppressLint("MissingPermission")
    suspend fun listen(ctx:Context,ready:()->Unit,preview:(String)->Unit):String=withContext(Dispatchers.IO){
        LocalSpeechModel.useModel(ctx){model->
            currentCoroutineContext().ensureActive()
            check(hasMicrophonePermission(ctx)){"请允许 AIDE 使用麦克风。"}
            val channel=AudioFormat.CHANNEL_IN_MONO
            val format=AudioFormat.ENCODING_PCM_16BIT
            val min=AudioRecord.getMinBufferSize(rate,channel,format)
            check(min>0){"设备不支持 16 kHz 单声道录音。"}
            val recorder=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,rate,channel,format,maxOf(rate*2,min*2))
            try {
                check(recorder.state==AudioRecord.STATE_INITIALIZED){"无法初始化麦克风。"}
                recorder.startRecording()
                check(recorder.recordingState==AudioRecord.RECORDSTATE_RECORDING){"无法录音，请检查麦克风开关。"}
                withContext(Dispatchers.Main){ready()}
                decodeSpeech(model,{frame->if(finishing)0 else recorder.read(frame,0,frame.size)},onset){text->
                    withContext(Dispatchers.Main){preview(text)}
                }
            }finally {
                recorder.release()
            }
        }
    }
}
