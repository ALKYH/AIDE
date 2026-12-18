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

// Feed the same 100 ms PCM frames from AudioRecord and from the offline integration test.
internal suspend fun decodeSpeech(model:Model,read:(ByteArray)->Int,partial:suspend (String)->Unit):String {
    Recognizer(model,rate.toFloat()).use {decoder->
        val pcm=ByteArray(rate/5)
        var previous=""
        while(true){
            currentCoroutineContext().ensureActive()
            val count=read(pcm)
            if(count==0)break
            check(count>0){"录音中断，请检查麦克风后重试。"}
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

internal class OfflineDictation {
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
                decodeSpeech(model,{frame->if(finishing)0 else recorder.read(frame,0,frame.size)}){text->
                    withContext(Dispatchers.Main){preview(text)}
                }
            }finally {
                recorder.release()
            }
        }
    }
}
