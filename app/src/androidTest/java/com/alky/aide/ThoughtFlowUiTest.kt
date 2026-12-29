package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Real chat screen with streamed public reasoning and a final answer. Run only on a disposable AVD
 * with -e thoughtProbe yes and an empty default workspace. */
class ThoughtFlowUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private val context=run.targetContext
    private val automation get()=run.uiAutomation

    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("captureSweep")!="yes")return
        SystemClock.sleep(380)
        val image=automation.takeScreenshot()
        File(context.getExternalFilesDir(null),"probe-$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG,100,it)
        }
        image.recycle()
    }

    @Test fun chatMenuChangesRequestAndReasoningStaysOutsideReply(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("thoughtProbe")=="yes")
        val prefs=context.getSharedPreferences("studio",0)
        val guide=context.getSharedPreferences("first-run",0)
        check(prefs.getString("chat","").isNullOrEmpty() && prefs.getString("url","").isNullOrEmpty())
        check(context.getSharedPreferences("projects",0).getString("active","default")=="default")
        val previous=prefs.all
        val complete=guide.getBoolean("complete",false)
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        fun waitFor(label:String){
            ui.waitUntil(15000){ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}
            ui.waitForIdle()
        }
        fun event(key:String,value:String):String {
            val choice=JSONObject().put("delta",JSONObject().put(key,value))
            return "data: "+JSONObject().put("choices",JSONArray().put(choice))+"\n\n"
        }
        try {
            val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            val host=HandshakeCertificates.Builder().heldCertificate(cert).build()
            val client=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
            HttpsURLConnection.setDefaultSSLSocketFactory(client.sslSocketFactory())
            MockWebServer().use {server->
                server.useHttps(host.sslSocketFactory(),false)
                server.start()
                val endpoint=server.url("/v1/chat/completions").toString()
                val model="AIDE-test"
                val stream=buildString {
                    append(event("reasoning_summary","检查构建脚本和依赖版本。\n"))
                    repeat(12){append(event("reasoning_content","比对第 ${it+1} 个模块的 Kotlin 版本和编译目标，检查构建依赖是否匹配。\n"))}
                    repeat(28){append(event("content","第 ${it+1} 项验证通过，依赖与编译目标一致。\n\n"))}
                    append(event("content","检查结束。"))
                    append("data: [DONE]\n\n")
                }
                // Throttle only response bytes. QueueDispatcher.peek() also
                // applies response throttling to the uploaded tool definitions.
                server.dispatcher=object:okhttp3.mockwebserver.Dispatcher(){
                    override fun dispatch(request:okhttp3.mockwebserver.RecordedRequest)=
                        MockResponse().setHeader("Content-Type","text/event-stream")
                            .setBody(stream).throttleBody(165,215,TimeUnit.MILLISECONDS)
                }
                prefs.edit().putString("url",endpoint).putString("model",model).putString("chatModel",model)
                    .putString("modelCapabilities."+chatDigest(endpoint),"""{"AIDE-test":["low","medium","high"]}""")
                    .putString("modelEngine",ModelEngine.Native.name).putString("chatSuggestions","关")
                    .putString("taskAlerts","关").commit()
                guide.edit().putBoolean("complete",true).commit()
                ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
                    .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                    try {
                        ui.waitForIdle()
                        ui.onNodeWithContentDescription("模型，当前"+model).performClick()
                        waitFor("推理强度")
                        ui.onNodeWithText("默认").assertIsSelected()
                        ui.onNodeWithText("管理模型").assertExists()
                        capture("effort-menu")
                        ui.onNodeWithText(offlineModel).performClick()
                        ui.waitUntil(5000){ui.onAllNodesWithText("推理强度").fetchSemanticsNodes().isEmpty()}
                        ui.onNodeWithText(offlineModel).assertIsSelected()
                        ui.onNodeWithText(model).performClick()
                        waitFor("高")
                        ui.onNodeWithText("极高").assertDoesNotExist()
                        capture("effort-levels")
                        ui.onNodeWithText("高").performClick()
                        ui.waitUntil(3000){prefs.getString(effortKey(endpoint,model),"")=="high"}
                        ui.waitForIdle()
                        ui.onNodeWithContentDescription("消息").performTextInput("请检查项目依赖")
                        ui.waitForIdle()
                        ui.onNodeWithContentDescription("发送").performTouchInput {click()}
                        ui.waitUntil(15000){server.requestCount>0}
                        val request=JSONObject(checkNotNull(server.takeRequest(2,TimeUnit.SECONDS)).body.readUtf8())
                        assertEquals("high",request.getString("reasoning_effort"))
                        assertTrue(request.getJSONArray("messages").toString().contains("general-purpose personal agent"))
                        if(prefs.getString("scheme.selection",null)==unboundScheme){
                            val tools=request.getJSONArray("tools").toString()
                            assertTrue(tools.contains("read_file") && tools.contains("create_document"))
                            assertFalse(tools.contains("gradle_build") || tools.contains("build_apk") || tools.contains("install_apk"))
                        }
                        waitFor("正在思考")
                        SystemClock.sleep(800)
                        ui.mainClock.advanceTimeBy(450)
                        capture("progress")
                        ui.waitUntil(20000){prefs.getString("chat","").orEmpty().contains("检查结束。")}
                        ui.mainClock.advanceTimeBy(1700)
                        ui.waitForIdle()
                        assertFalse(prefs.getString("chat","").orEmpty().contains("比对第"))
                        val turn=prefs.getString("turn.first.0","")
                        val saved=prefs.getString("summary.$turn","").orEmpty()
                        assertTrue(saved.contains("比对第 12 个模块"))
                        capture("answer")
                        ui.onNodeWithContentDescription("模型，当前"+model).performClick()
                        waitFor("管理模型")
                        ui.onNodeWithText("管理模型").performClick()
                        waitFor("保存模型配置")
                        ui.onNodeWithText("保存模型配置").performScrollTo()
                        ui.waitForIdle()
                        capture("effort-settings")
                        ui.onNodeWithText("推理强度").performClick()
                        waitFor("中")
                        ui.onNodeWithText("中").performClick()
                        ui.onNodeWithText("保存模型配置").performScrollTo().performClick()
                        ui.waitUntil(4000){prefs.getString(effortKey(endpoint,model),"")=="medium"}
                    }catch(e:Throwable){
                        capture("thought-error")
                        throw e
                    }
                }
            }
        }finally{
            HttpsURLConnection.setDefaultSSLSocketFactory(tls)
            val edit=prefs.edit()
            for(key in prefs.all.keys-previous.keys)edit.remove(key)
            for((key,value) in previous)when(value){
                is String->edit.putString(key,value)
                is Boolean->edit.putBoolean(key,value)
                is Int->edit.putInt(key,value)
                is Long->edit.putLong(key,value)
            }
            edit.commit()
            guide.edit().putBoolean("complete",complete).commit()
        }
    }
}
