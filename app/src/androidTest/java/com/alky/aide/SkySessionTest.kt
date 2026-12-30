package com.alky.aide

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection

/** Explicit opt-in. Fresh demo, pre-authorized broker and manual Android capture consent. */
class SkySessionTest {
    @Test fun countThreeTimes(){
        val mode=InstrumentationRegistry.getArguments().getString("skySession")
        assumeTrue(Build.VERSION.SDK_INT>=34 && mode in listOf("http","live","local","refresh","interrupt","long","pause","recovery","visualFallback","foreign"))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val direct=InstrumentationRegistry.getArguments().getString("controlsOnly")=="1"
        val access=InstrumentationRegistry.getArguments().getString("skyAccess")=="1"
        if(access)InstrumentationRegistry.getInstrumentation().getUiAutomation(
            android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        // Instrumentation restarts the process. Allow the tester to re-enable
        // the service from Android settings before requesting screen sharing.
        if(access && SkyAccessibility.connected==null){
            context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            runBlocking {withTimeout(90000){while(SkyAccessibility.connected==null)delay(150)}}
        }
        val target=checkNotNull(context.skyTarget("dev.aide.skytest"))
        // Dedicated, disposable emulator only. The local fixture emits Count taps only.
        val virtual=InstrumentationRegistry.getArguments().getString("skyVirtual")=="1"
        val settings=context.getSharedPreferences("studio",0)
        val binding=if(virtual){
            check(Build.HARDWARE=="ranchu" && mode=="http" && access && direct)
            check(settings.phoneAccess()==phoneControl && settings.usePhoneDisplay() &&
                settings.getString("phone.channel","")=="Shizuku" && DeviceAccess.brokerReady())
            check(!settings.contains("url") && !settings.contains("chatModel"))
            SkyBinding.current(context)
        }else null
        val handoff=if(binding==null)PhoneHandoff(target.pkg) else
            PhoneHandoff(target.pkg,PhoneParent(binding,""),card="virtual-fixture",screen=PhoneScreen.Virtual)
        val goal=when(mode){"long"->24;"visualFallback"->1;else->3}
        val rejectedImage=java.util.concurrent.atomic.AtomicBoolean()
        val calls=AtomicInteger()
        val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val host=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val tls=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val client=OkHttpClient.Builder().sslSocketFactory(tls.sslSocketFactory(),tls.trustManager).build()
        val server=MockWebServer()
        server.useHttps(host.sslSocketFactory(),false)
        server.protocols=listOf(Protocol.HTTP_1_1)
        fun answer(payload:String,live:Boolean):String {
            val step=calls.incrementAndGet()
            val body=JSONObject(payload)
            val items=if(live)body.getJSONObject("response").getJSONArray("input") else body.getJSONArray("messages")
            var frame:JSONObject?=null
            var images=0
            for(i in 0 until items.length()){
                val m=items.getJSONObject(i)
                val parts=m.optJSONArray("content")
                if(!live && parts==null && m.optString("role")=="user"){
                    val info=m.optString("content").substringAfterLast('\n')
                    if(info.startsWith("{"))frame=JSONObject(info)
                }
                if(parts!=null)for(j in 0 until parts.length()){
                    val part=parts.getJSONObject(j)
                    if(part.has("image_url")){
                        val url=if(live)part.getString("image_url") else part.getJSONObject("image_url").getString("url")
                        require(url.startsWith("data:image/jpeg;base64,/9j/"))
                        images++
                    }
                    val item=part.optString("text").substringAfterLast('\n')
                    if(item.startsWith("{"))frame=JSONObject(item)
                }
                if(m.optString("role")=="tool" || m.optString("type")=="function_call_output")
                    frame=JSONObject(m.getString(if(live)"output" else "content"))
            }
            require(images==if(direct || mode=="visualFallback")0 else 1)
            val current=checkNotNull(frame)
            val controls=current.getString("controls")
            val n=Regex("Count = (\\d+)").find(controls)?.groupValues?.get(1)?.toInt() ?: 0
            Log.i("SkyQA","fixture $mode request=$step count=$n live=$live")
            if(mode=="foreign"){
                require(step==1)
                context.startActivity(checkNotNull(context.packageManager.getLaunchIntentForPackage("com.google.android.deskclock"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Thread.sleep(1300)
            }
            if(mode=="recovery"){
                if(step==1){
                    context.startActivity(Intent().setClassName(target.pkg,target.pkg+".Demo\$Details")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    Thread.sleep(1300)
                }
                if(step==2)require(live && "Details · Ready" in controls)
                if(step==3){
                    require(live && n==1)
                    return JSONObject().put("type","error").put("error",JSONObject().put("code","model_not_found")).toString()
                }
                if(step>=4)require(!live && n==minOf(step-3,3))
            }
            Thread.sleep(if(step==1 && mode in listOf("refresh","interrupt"))4000 else 120)
            val done=n==goal || (mode=="long" && step in 2..3) || mode=="pause"
            val verdict=JSONObject().put("status","done").put("frame",current.getString("frame"))
                .put("result","verified").put("evidence","Count = $n").toString()
            val line=controls.lines().single {it.substringAfter("] ").equals("Count",true)}
            val (l,t,r,b)=line.substringAfter("[").substringBefore("]").split(",").map(String::toInt)
            val args=JSONObject().put("frame",current.getString("frame")).put("x",(l+r)/2).put("y",(t+b)/2)
            val fn=JSONObject().put("name","skydive_tap").put("arguments",args.toString())
            if(!live){
                val call=JSONObject().put("type","function").put("id","call_$step").put("function",fn)
                val message=msg("assistant",if(done)verdict else "")
                if(!done)message.put("tool_calls",JSONArray().put(call))
                return JSONObject().put("choices",JSONArray().put(JSONObject().put("message",message))).toString()
            }
            val output=if(done)JSONObject().put("type","message").put("content",JSONArray().put(
                JSONObject().put("type","output_text").put("text",verdict)))
                else fn.put("type","function_call").put("call_id","call_$step")
            return JSONObject().put("type","response.done").put("response",JSONObject().put("status","completed")
                .put("output",JSONArray().put(output))).toString()
        }
        server.dispatcher=object:okhttp3.mockwebserver.Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse {
                if(mode=="visualFallback"){
                    if(request.method!="POST")return MockResponse().setResponseCode(404)
                    if(!rejectedImage.get()){
                        require(request.body.readUtf8().contains("image_url"))
                        rejectedImage.set(true)
                        Log.i("SkyQA","fixture rejected image")
                        return MockResponse().setResponseCode(415)
                    }
                }
                if(mode=="long" && calls.get()==9){
                    calls.incrementAndGet()
                    return MockResponse().setResponseCode(503)
                }
                if(request.method=="POST")return MockResponse().setBody(answer(request.body.readUtf8(),false))
                return MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
                    override fun onMessage(webSocket:WebSocket,text:String){webSocket.send(answer(text,true))}
                    override fun onClosing(webSocket:WebSocket,code:Int,reason:String){webSocket.close(1000,null)}
                })
            }
        }
        server.start()
        val base=server.url("/v1").toString()
        val live=mode !in listOf("http","local","long")
        val interrupt=mode=="interrupt"
        if(interrupt && !LocalSpeechModel.installed(context))runBlocking {
            val file=java.io.File(context.cacheDir,"asr-model.zip")
            withContext(Dispatchers.Main){LocalSpeechModel.deploy(context,android.net.Uri.fromFile(file))}
            withTimeout(60000){while(withContext(Dispatchers.Main){LocalSpeechModel.progress!=null})delay(100)}
            check(LocalSpeechModel.installed(context)){LocalSpeechModel.notice}
        }
        val request=SkyRequest(if(mode=="refresh")"计数到三" else "点击 Count $goal 次",handoff)
        val config=SkyLaunch(interrupt,"fixture",base,"",false,ModelEngine.Native,accessibility=access,controlsOnly=direct,realtime=live,quickTap=mode=="local",bargeIn=interrupt,
            virtual=virtual,binding=binding,channel=if(virtual)"Shizuku" else "自动",
            speechSource={ctx,ready,onset,partial->
                withContext(Dispatchers.IO){
                    LocalSpeechModel.useModel(ctx){model->
                        while(calls.get()==0)delay(10)
                        withContext(Dispatchers.Main){ready()}
                        val begin=SystemClock.elapsedRealtime()
                        java.io.File(ctx.cacheDir,"asr-test.pcm").inputStream().use {source->
                            decodeSpeech(model,{Thread.sleep(20);source.read(it).coerceAtLeast(0)},{
                                withContext(Dispatchers.Main){
                                    Log.i("SkyQA","speech onset ms="+(SystemClock.elapsedRealtime()-begin))
                                    onset()
                                }
                            }){text->
                                withContext(Dispatchers.Main){
                                    Log.i("SkyQA","first speech partial ms="+(SystemClock.elapsedRealtime()-begin))
                                    partial(text)
                                }
                            }
                        }
                    }
                }
            },clientFactory={useLive->
                if(useLive)SkyRealtime(base,"fixture","",client) else Agent(base,"fixture",""){url->
                    (url.openConnection() as HttpsURLConnection).apply {sslSocketFactory=tls.sslSocketFactory()}
                }
            })
        try {
            if(virtual)settings.edit().putString("url",base).putString("chatModel","fixture").commit()
            val start=CompletableDeferred<Long>()
            ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).setAction(Intent.ACTION_SEND)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
                scenario.onActivity {activity->
                    if(direct){
                        start.complete(SystemClock.elapsedRealtime())
                        SkyDeviceService.start(activity,config,null,request)
                        return@onActivity
                    }
                    val launcher=activity.activityResultRegistry.register("sky.test",ActivityResultContracts.StartActivityForResult()){
                        check(it.resultCode==Activity.RESULT_OK)
                        start.complete(SystemClock.elapsedRealtime())
                        SkyDeviceService.start(activity,config,checkNotNull(it.data),request)
                    }
                    launcher.launch(activity.getSystemService(MediaProjectionManager::class.java)
                        .createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()))
                }
                runBlocking {
                    val begin=withTimeout(90000){start.await()}
                    if(mode=="pause"){
                        withTimeout(30000){while(!handoff.progress.value.startsWith("尚未完成"))delay(100)}
                        assertFalse(handoff.result.isCompleted)
                        assertEquals(4,calls.get())
                        Log.i("SkyQA","paused before false success")
                        return@runBlocking
                    }
                    val approvals=if(virtual)launch {
                        var last=""
                        var approved=0
                        while(isActive){
                            val display=PhoneDisplayControl.session.value
                            val prompt=display?.prompt?.value
                            if(display!=null && prompt!=null && last!=prompt){
                                check(display.card=="virtual-fixture" && ++approved<=3)
                                check(prompt.substringBefore('\n').endsWith(target.pkg) &&
                                    prompt.substringAfter('\n').matches(Regex("""点击 \d+, \d+""")))
                                display.approve(true,prompt)
                                last=prompt
                            }
                            delay(50)
                        }
                    }else null
                    val answer=try {withTimeout(100000){handoff.result.await()}}finally{approvals?.cancel()}
                    if(virtual)assertTrue(answer,"Count = 3" in answer)
                    Log.i("SkyQA","e2e $mode ms="+(SystemClock.elapsedRealtime()-begin)+" calls="+calls+" answer="+answer)
                    if(mode=="foreign"){
                        assertTrue(answer,answer.contains("前台已切换"))
                        assertEquals(1,calls.get())
                    }else if(mode=="interrupt"){
                        assertTrue(answer,answer.contains("已切换"))
                        assertEquals(1,calls.get())
                        delay(4700) // allow the late fixture action to arrive after interruption
                        assertEquals(1,calls.get())
                    }else if(mode=="local"){
                        assertTrue(answer,answer.contains("发送 3 次点击"))
                        assertEquals(0,calls.get())
                    }else {
                        assertTrue(answer,answer.contains("verified"))
                        when(mode){
                            "visualFallback"->{
                                assertTrue(rejectedImage.get())
                                assertTrue(answer,answer.contains("Count = 1") && answer.contains("已改用控件文字"))
                                assertEquals(3,calls.get())
                            }
                            "recovery"->{
                                assertTrue(answer,answer.contains("Count = 3") && answer.contains("已执行 3 步"))
                                assertEquals(7,calls.get())
                            }
                            "refresh"->assertTrue(calls.get() in 6..10)
                            "long"->{
                                assertTrue(answer,answer.contains("Count = 24") && answer.contains("已执行 24 步"))
                                assertEquals(29,calls.get())
                            }
                            else->assertEquals(5,calls.get())
                        }
                        if(mode=="live")assertEquals(1,server.requestCount)
                    }
                }
            }
        }finally {
            context.stopService(Intent(context,SkyDeviceService::class.java))
            if(virtual)settings.edit().remove("url").remove("chatModel").commit()
            server.shutdown()
        }
    }
}
