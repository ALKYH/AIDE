package com.alky.aide

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import javax.net.ssl.HttpsURLConnection
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

// Opt-in on a disposable emulator with two launcher apps. Grant a control channel,
// overlays and phone control in Settings first. Only -e share 1 requires capture consent.
class PhoneFlowTest {
    @get:Rule val ui=createEmptyComposeRule()

    // Read only the new turn. Repeated tasks can have identical results in earlier cards.
    private fun awaitPhoneTurn(prefs:SharedPreferences,before:String,task:String,detail:String,
        reply:String?=null,timeout:Long=25000,onPoll:()->Unit={}){
        val prefix=if(before.isEmpty())"" else before+"\n\n"
        fun lines():List<String>{
            val chat=prefs.getString("chat","").orEmpty()
            if(!chat.startsWith(prefix))return emptyList()
            return chatLines(chat.substring(prefix.length)).map {it.text}
        }
        var id=""
        ui.waitUntil(timeout){
            onPoll()
            val appended=lines()
            val key=appended.getOrNull(1)?.takeIf {it.startsWith("工具 · @")} ?: return@waitUntil false
            id=key.removePrefix("工具 · @")
            val state=JSONObject(prefs.getString("call.$id","{}")!!).optString("state")
            state.isNotBlank() && state!="running" && (state!="ok" || reply==null || appended.size>=3)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        val card=JSONObject(prefs.getString("call.$id",null)!!)
        assertEquals(phoneTool,card.getString("name"))
        assertEquals("ok",card.getString("state"))
        assertTrue(card.getString("detail").contains(detail))
        assertFalse(card.getString("detail").startsWith("助手 · "))
        assertEquals(prefs.getString(ChatTimeline(prefs).turnKey(prefix.length),null),card.getString("turn"))
        assertFalse(before.contains("工具 · @$id"))
        assertEquals(listOfNotNull("你 · $task","工具 · @$id",reply?.let {"助手 · $it"}),lines())
    }

    private fun sendFromOverlay(automation:UiAutomation,prefs:SharedPreferences,binding:SkyBinding){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val oldFlags=automation.serviceInfo.flags
        automation.serviceInfo=automation.serviceInfo.apply {
            flags=oldFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        fun find(root:AccessibilityNodeInfo,label:String)=root.findAccessibilityNodeInfosByText(label)
            .firstOrNull {it.packageName==context.packageName && it.contentDescription?.toString()==label && it.isVisibleToUser}
        fun node(label:String):AccessibilityNodeInfo {
            repeat(60){
                automation.windows.forEach {window->window.root?.let {find(it,label)}?.let {return it}}
                Thread.sleep(100)
            }
            error("未找到悬浮窗控件 $label")
        }
        fun click(label:String)=assertTrue(label,node(label).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        try {
            click("展开工具")
            // Scope both strings to the overlay. The same text also exists in Studio underneath it.
            ui.waitUntil(8000){
                automation.windows.any {window->
                    val root=window.root ?: return@any false
                    find(root,"输入文字任务")!=null && listOf("查看刚才的计数","同轮收到了计数结果").all {text->
                        root.findAccessibilityNodeInfosByText(text).any {it.isVisibleToUser}
                    }
                }
            }
            if(InstrumentationRegistry.getArguments().getString("skyShots")=="1"){
                Thread.sleep(350)
                val image=checkNotNull(automation.takeScreenshot())
                try {
                    context.cacheDir.resolve("phone-live.png").outputStream().use {
                        check(image.compress(Bitmap.CompressFormat.PNG,100,it))
                    }
                }finally {image.recycle()}
            }
            val before=prefs.getString("chat","").orEmpty()
            val task="打开 Sky Test"
            click("输入文字任务")
            val editor=node("悬浮窗任务输入")
            assertTrue(editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,task)
            }))
            click("发送文字任务")
            awaitPhoneTurn(prefs,before,task,"已核验 · 已打开 Sky Test")
            assertEquals(binding,SkyBinding.current(context))
            ui.waitUntil(4000){PhoneOverlayCall.activeCard==null}
            click("输入文字任务")
            node("悬浮窗任务输入")
            val saved=prefs.getString("chat",null)
            click("取消输入")
            node("输入文字任务")
            assertEquals(saved,prefs.getString("chat",null))
            click("关闭悬浮窗")
            ui.waitUntil(6000){!SkyDeviceService.inConversation(context)}
            Log.i("PhoneEdgeQA","verified live summary, overlay tool turn, cancel and close")
        }finally {automation.serviceInfo=automation.serviceInfo.apply {flags=oldFlags}}
    }

    // Opt-in on a disposable emulator running the edge fixture. Exercise the real
    // conversation, accessibility IPC and overlay. Script the model for a bad point,
    // a fresh read, independent verification, then continuation of the same parent.
    @Test fun delegatedPhoneEdges(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("phoneEdge")=="yes" &&
            android.os.Build.HARDWARE=="ranchu")
        val run=InstrumentationRegistry.getInstrumentation()
        val automation=run.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val ctx=run.targetContext
        val prefs=ctx.getSharedPreferences("studio",0)
        check(!prefs.contains("chat") && !prefs.contains("url"))
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val marker="薄荷河流"
        val evidence="BottomEdge = 4"
        val server=MockWebServer()
        val stages=java.util.concurrent.CopyOnWriteArrayList<String>()
        val frames=mutableSetOf<String>()
        server.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse {
                val body=JSONObject(request.body.readUtf8())
                val messages=body.getJSONArray("messages")
                val tail=messages.getJSONObject(messages.length()-1)
                fun tool(id:String,name:String,args:JSONObject)=call(name,args).apply {
                    getJSONArray("tool_calls").getJSONObject(0).put("id",id)
                }
                val answer=when {
                    tail.optString("role")=="tool" && tail.optString("tool_call_id")=="device-task"->{
                        check(evidence in tail.getString("content"))
                        stages.add("resumed")
                        reply("同轮收到了计数结果")
                    }
                    body.optJSONArray("tools")?.toString()?.contains(phoneTool)==true->{
                        check("手机操作请求" in messages.toString())
                        stages.add("parent")
                        tool("device-task",phoneTool,JSONObject().put("task","核对上面提到的计数值").put("app","Sky Test"))
                    }
                    else->{
                        check(marker in tail.getString("content"))
                        val info=JSONObject(tail.getString("content").substringAfterLast('\n'))
                        val frame=info.getString("frame")
                        check(frames.add(frame) && evidence in info.getString("controls"))
                        if(frames.size==1){
                            stages.add("bad-point")
                            tool("bad-point",SkyTool.Tap.wire,JSONObject().put("frame",frame).put("x",0).put("y",0))
                        }else{
                            stages.add("verify")
                            reply(JSONObject().put("status","done").put("result",evidence).put("evidence",evidence)
                                .put("frame",frame).toString())
                        }
                    }
                }
                return MockResponse().setBody(JSONObject().put("choices",JSONArray().put(JSONObject().put("message",answer)))
                    .put("usage",JSONObject().put("prompt_tokens",30).put("completion_tokens",3)).toString())
            }
        }
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder()
                .addTrustedCertificate(cert.certificate).build().sslSocketFactory())
            server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),false)
            server.start()
            prefs.setPhoneAccess(phoneControl)
            prefs.edit().putString("phone.channel","无障碍").putString("phone.share","off")
                .putString("url",server.url("/v1").toString()).putString("model","fixture")
                .putString("chatModel","fixture").putString("modelEngine",ModelEngine.Native.name)
                .putString("chat","你 · 项目代号为"+marker+"\n\n助手 · 已收到代号")
                .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
            ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
            Log.i("PhoneEdgeQA","waiting for service")
            ui.waitUntil(40000){SkyAccessibility.connected!=null}
            ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                val binding=SkyBinding.current(ctx)
                fun send(task:String,expected:String,reply:String?=null){
                    val before=prefs.getString("chat","").orEmpty()
                    ui.waitUntil(15000){ui.onAllNodesWithContentDescription("消息").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithContentDescription("消息").performTextReplacement(task)
                    ui.onNodeWithContentDescription("发送").performClick()
                    val start=SystemClock.elapsedRealtime()
                    try {
                        awaitPhoneTurn(prefs,before,task,expected,reply){
                            if(stages.size<=1){
                                val ask=ui.onAllNodesWithText("仅允许这次")
                                if(runCatching {ask.fetchSemanticsNodes().isNotEmpty()}.getOrDefault(false))
                                    ask.onFirst().performClick()
                            }
                        }
                    }catch(e:Throwable){
                        Log.e("PhoneEdgeQA","stages=$stages tail="+prefs.getString("chat","").orEmpty().takeLast(160))
                        throw e
                    }
                    assertEquals(binding,SkyBinding.current(ctx))
                    Log.i("PhoneEdgeQA","verified $expected ms="+(SystemClock.elapsedRealtime()-start))
                    Thread.sleep(850)
                }
                for(label in listOf("LeftEdge","RightEdge","TopEdge","BottomEdge"))
                    send("打开 Sky Test，点击 "+label,"已向「"+label+"」发送 1 次点击")
                send("打开 Sky Test，查看刚才的计数并回来汇总",evidence,"同轮收到了计数结果")
                assertEquals(listOf("parent","bad-point","verify","verify","resumed"),stages.toList())
                val timeline=ChatTimeline(prefs)
                val rows=timeline.rows.read(prefs.getString("chat","").orEmpty(),false)
                val offset=rows.first {it.role=="你"}.offset
                assertEquals(165L,timeline.readUsage(binding.thread,offset)?.parts?.total)
                assertEquals(5,rows.count {it.role=="工具" && it.body.startsWith("@")})
                Log.i("PhoneEdgeQA","verified $stages usage=165")
                sendFromOverlay(automation,prefs,binding)
            }
        } finally {
            prefs.setPhoneAccess(phoneOff)
            ctx.stopService(Intent(ctx,SkyDeviceService::class.java))
            server.shutdown()
            HttpsURLConnection.setDefaultSSLSocketFactory(tls)
        }
    }

    // Stop only the device service after a real window observation. The
    // calling model must receive a failure under the original tool call id.
    @Test fun interruptedPhoneReturnsToParent(){
        val run=InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("phoneEdge")=="yes" && android.os.Build.HARDWARE=="ranchu" && android.os.Build.VERSION.SDK_INT>=34)
        val automation=run.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val ctx=run.targetContext
        val prefs=ctx.getSharedPreferences("studio",0)
        check(!prefs.contains("chat") && !prefs.contains("url"))
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val observer=java.util.concurrent.CountDownLatch(1)
        val windows=ctx.getSystemService(android.view.WindowManager::class.java)
        val marker=android.view.View(ctx).apply {setBackgroundColor(android.graphics.Color.MAGENTA)}
        var overlayPresent=false
        val hold=java.util.concurrent.CountDownLatch(1)
        val calls=java.util.concurrent.CopyOnWriteArrayList<String>()
        val server=MockWebServer()
        server.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse {
                val body=JSONObject(request.body.readUtf8())
                val messages=body.getJSONArray("messages")
                val last=messages.getJSONObject(messages.length()-1)
                val message=when {
                    last.optString("tool_call_id")=="watch-1"->{
                        check("手机工具未完成" in last.getString("content"))
                        calls.add("continued")
                        reply("其余步骤已继续")
                    }
                    body.optJSONArray("tools")?.toString()?.contains(phoneTool)==true->{
                        calls.add("parent")
                        call(phoneTool,JSONObject().put("task","核对当前计数值").put("app","Sky Test")).apply {
                            getJSONArray("tool_calls").getJSONObject(0).put("id","watch-1")
                        }
                    }
                    else->{
                        val content=last.optJSONArray("content")
                        val image=content?.let {parts-> (0 until parts.length()).mapNotNull {index->
                            parts.optJSONObject(index)?.optJSONObject("image_url")?.optString("url")
                        }.firstOrNull() }
                        val observed=if(image!=null){
                            val bytes=android.util.Base64.decode(image.substringAfter("base64,"),android.util.Base64.DEFAULT)
                            val bitmap=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size)
                            val pixel=bitmap.getPixel(bitmap.width/2,bitmap.height/2)
                            bitmap.recycle()
                            if(android.graphics.Color.red(pixel)>200 && android.graphics.Color.blue(pixel)>200 &&
                                android.graphics.Color.green(pixel)<65)"overlay leaked" else "window"
                        }else "controls"
                        calls.add(observed)
                        observer.countDown()
                        hold.await(20,java.util.concurrent.TimeUnit.SECONDS)
                        reply("未执行")
                    }
                }
                return MockResponse().setBody(JSONObject().put("choices",JSONArray().put(JSONObject().put("message",message))).toString())
            }
        }
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build().sslSocketFactory())
            server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),false)
            server.start()
            prefs.setPhoneAccess(phoneControl)
            prefs.edit().putString("phone.channel","无障碍").putString("phone.share","on")
                .putString(phoneDisplayKey,"虚拟屏").putString("url",server.url("/v1").toString())
                .putString("model","fixture").putString("chatModel","fixture").putString("modelEngine",ModelEngine.Native.name)
                .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
            ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
            Log.i("PhoneEdgeQA","waiting for service")
            ui.waitUntil(40000){SkyAccessibility.connected!=null}
            ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                // An independent, non-secure overlay must not appear in the
                // image delivered to the model, even away from AIDE's bubble.
                run.runOnMainSync {
                    val params=android.view.WindowManager.LayoutParams(150,150,
                        android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        android.graphics.PixelFormat.OPAQUE)
                    params.gravity=android.view.Gravity.CENTER
                    windows.addView(marker,params)
                    overlayPresent=true
                }
                ui.waitUntil(15000){ui.onAllNodesWithContentDescription("消息").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithContentDescription("消息").performTextReplacement("打开 Sky Test，查看计数并回来汇总")
                ui.onNodeWithContentDescription("发送").performClick()
                ui.waitUntil(15000){ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithText("主屏").performClick()
                ui.onNodeWithText("仅允许这次").performClick()
                ui.waitUntil(25000){observer.count==0L}
                assertEquals("dev.aide.skytest",automation.rootInActiveWindow?.packageName?.toString())
                ctx.stopService(Intent(ctx,SkyDeviceService::class.java))
                ui.waitUntil(15000){prefs.getString("chat","").orEmpty().contains("其余步骤已继续")}
                val id=chatLines(prefs.getString("chat","").orEmpty()).single {row->row.text.startsWith("工具 · @")}.text.substringAfter("@")
                assertEquals("failed",JSONObject(prefs.getString("call.$id","{}")!!).getString("state"))
                assertEquals("虚拟屏",prefs.getString(phoneDisplayKey,null))
                assertEquals(listOf("parent","window","continued"),calls.toList())
                Log.i("PhoneEdgeQA","verified $calls card=failed")
            }
        } finally {
            hold.countDown()
            if(overlayPresent)run.runOnMainSync {windows.removeViewImmediate(marker)}
            prefs.setPhoneAccess(phoneOff)
            ctx.stopService(Intent(ctx,SkyDeviceService::class.java))
            server.shutdown()
            HttpsURLConnection.setDefaultSSLSocketFactory(tls)
        }
    }

    @Test fun implicitCallUsesVirtualDespiteMainPreference(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("phoneEdge")=="yes" &&
            android.os.Build.HARDWARE=="ranchu" && android.os.Build.VERSION.SDK_INT>=34)
        val run=InstrumentationRegistry.getInstrumentation()
        val automation=run.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        automation.serviceInfo=automation.serviceInfo.apply { flags=flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        val ctx=run.targetContext
        val prefs=ctx.getSharedPreferences("studio",0)
        check(!prefs.contains("chat") && !prefs.contains("url"))
        prefs.setPhoneAccess(phoneControl)
        prefs.edit().putString("phone.channel","Shizuku").putString("phone.share","on")
            .putString(phoneDisplayKey,"主屏").putString("chatSuggestions","关").putString("taskAlerts","关").commit()
        ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        try {
            Log.i("PhoneEdgeQA","waiting for service")
            ui.waitUntil(30000){prefs.canStartVirtualPhone()}
            val clock=checkNotNull(ctx.skyTarget("com.android.deskclock"))
            ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                ui.waitUntil(15000){ui.onAllNodesWithContentDescription("消息").fetchSemanticsNodes().isNotEmpty()}
                val request="打开 "+clock.pkg
                ui.onNodeWithContentDescription("消息").performTextReplacement(request)
                ui.onNodeWithContentDescription("发送").performClick()
                awaitPhoneTurn(prefs,"",request,"已核验 · 已打开 "+clock.label){
                    ui.onNodeWithText("仅允许这次").assertDoesNotExist()
                }
                assertTrue(SkyDeviceService.inConversation(ctx))
                assertTrue(automation.windowsOnAllDisplays.let {list->
                    (0 until list.size()).any {i->list.keyAt(i)>0 && list.valueAt(i).any {window->
                        window.root?.packageName?.toString()==clock.pkg
                    }}
                })
                assertEquals(ctx.packageName,automation.rootInActiveWindow?.packageName?.toString())
                assertFalse(prefs.usePhoneDisplay())
                Log.i("PhoneEdgeQA","verified implicit call on secondary display")
            }
        } finally {
            prefs.setPhoneAccess(phoneOff)
            ctx.stopService(Intent(ctx,SkyDeviceService::class.java))
        }
    }

    @Test fun consecutiveChatRequests(){
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("phoneFlow")=="1")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val settings=context.getSharedPreferences("studio",0)
        val access=args.getString("access")=="1"
        if(access)InstrumentationRegistry.getInstrumentation().getUiAutomation(
            android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val rounds=args.getString("rounds")?.toInt()?.coerceIn(1,20) ?: 1
        val share=args.getString("share")=="1"
        val oldShare=settings.getString("phone.share",null)
        val oldChannel=settings.getString("phone.channel",null)
        val apps=context.skyTargets()
        val targets=listOf("first","second").map {checkNotNull(apps.resolveApp(args.getString(it).orEmpty()))}
        assertNotEquals(targets.first(),targets.last())
        assertEquals(phoneControl,settings.phoneAccess())
        val guide=context.getSharedPreferences("first-run",0)
        val complete=guide.getBoolean("complete",false)
        guide.edit().putBoolean("complete",true).commit()
        try {
            settings.edit().putString("phone.share",if(share)"on" else "off")
                .putString("phone.channel",if(access)"无障碍" else if(args.getString("root")=="1")"Root" else "Shizuku").commit()
            if(access && SkyAccessibility.connected==null){
                // Starting instrumentation kills the service process. Allow the
                // tester to reconnect it through Android's own settings UI.
                context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ui.waitUntil(90000){SkyAccessibility.connected!=null}
            }
            ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                ui.waitUntil(25000){ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size==1}
                Thread.sleep(1200)
                val binding=SkyBinding.current(context)
                val prefs=context.getSharedPreferences(projectPrefs(binding.project),0)
                val requests=targets.map {"打开 "+it.pkg to "已核验 · 已打开 "+it.label}.toMutableList()
                if(args.getString("tap")=="1")requests+=("打开 Sky Test，点击 Count" to "已向「Count」发送 1 次点击")
                repeat(rounds){round->for((index,pair) in requests.withIndex()){
                    val old=prefs.getString("chat","").orEmpty()
                    ui.onNode(hasSetTextAction()).performTextReplacement(pair.first)
                    ui.waitForIdle()
                    Thread.sleep(500)
                    val start=SystemClock.elapsedRealtime()
                    ui.onNodeWithContentDescription("发送").performClick()
                    awaitPhoneTurn(prefs,old,pair.first,pair.second,timeout=if(share)80000 else 18000){
                        val ask=ui.onAllNodesWithText("仅允许这次")
                        if(runCatching {ask.fetchSemanticsNodes().isNotEmpty()}.getOrDefault(false))
                            ask.onFirst().performClick()
                    }
                    assertEquals(binding,SkyBinding.current(context))
                    assertTrue(SkyDeviceService.inConversation(context))
                    Log.i("PhoneFlow","verified round=$round request=$index ms=${SystemClock.elapsedRealtime()-start} share=$share access=$access")
                    Thread.sleep(1800)
                }}
                Thread.sleep(1800)
                settings.setPhoneAccess(phoneOff)
                ui.waitUntil(6000){!SkyDeviceService.inConversation(context)}
                Log.i("PhoneFlow","revocation stopped session")
            }
        }finally {
            context.stopService(Intent(context,SkyDeviceService::class.java))
            settings.setPhoneAccess(phoneControl)
            settings.edit().putString("phone.share",oldShare).putString("phone.channel",oldChannel).commit() // Flush pending writes before instrumentation exits.
            guide.edit().putBoolean("complete",complete).commit()
        }
    }
}
