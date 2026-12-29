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
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.QueueDispatcher
import java.util.concurrent.CountDownLatch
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

/** Real chat and approval screens with a delayed HTTPS model fixture. Run only on a disposable AVD
 * with -e schemeProbe yes and an empty default workspace. */
class SchemeChatUiTest {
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

    @Test fun chatQuestionGuidanceApprovalAndPublishedScheme(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("schemeProbe")=="yes")
        val prefs=context.getSharedPreferences("studio",0)
        val guide=context.getSharedPreferences("first-run",0)
        check(prefs.getString("chat","").isNullOrEmpty() && prefs.getString("url","").isNullOrEmpty())
        check(context.getSharedPreferences("projects",0).getString("active","default")=="default")
        val previous=prefs.all
        val complete=guide.getBoolean("complete",false)
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        fun waitForText(label:String){
            ui.waitUntil(18000){ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}
        }
        fun reply(message:JSONObject)=MockResponse().setBody(
            JSONObject().put("choices",JSONArray().put(JSONObject().put("message",message))).toString())
        fun call(id:String,name:String,args:JSONObject)=reply(msg("assistant","").put("tool_calls",JSONArray()
            .put(JSONObject().put("id",id).put("type","function")
                .put("function",JSONObject().put("name",name).put("arguments",args.toString())))))
        fun publish(id:String)=call(id,publishSchemeTool,JSONObject().put("spec","""{"scheme":"aide://schemas/toolchain/v1",
            "id":"$id","name":"方案-$id","engine":"termux","steps":[{"name":"检查","args":["npm","test"]}],
            "outputs":[],"ui":{"cards":[{"title":"测试工作流","items":[{"type":"status"},{"type":"actions",
            "buttons":[{"title":"开始检查","action":"run","icon":"play","style":"primary"}]}]}]}}"""))
        try {
            val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            val host=HandshakeCertificates.Builder().heldCertificate(cert).build()
            val client=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
            HttpsURLConnection.setDefaultSSLSocketFactory(client.sslSocketFactory())
            MockWebServer().use {server->
                server.useHttps(host.sslSocketFactory(),false)
                val releaseOld=CountDownLatch(1)
                server.dispatcher=object:QueueDispatcher(){
                    override fun dispatch(request:RecordedRequest):MockResponse {
                        val response=super.dispatch(request)
                        if(response.headers["X-Old"]=="yes")releaseOld.await(25,TimeUnit.SECONDS)
                        return response
                    }
                }
                server.start()
                server.enqueue(call("question",askUserTool,JSONObject().put("question","使用哪个环境？")
                    .put("options",JSONArray(listOf("使用 Termux","使用 MicroPython")))))
                server.enqueue(publish("outdated").setHeader("X-Old","yes"))
                server.enqueue(publish("revised"))
                server.enqueue(reply(msg("assistant","已完成方案设计。")))
                server.enqueue(publish("rejected"))
                server.enqueue(reply(msg("assistant","已保留原方案。")))
                prefs.edit().putString("url",server.url("/v1").toString()).putString("model","local-fixture")
                    .putString("chatModel","local-fixture").putString("modelEngine",ModelEngine.Native.name)
                    .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
                guide.edit().putBoolean("complete",true).commit()
                ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
                    .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                    try {
                        ui.waitForIdle()
                        ui.waitUntil(12000){
                            ui.onAllNodes(hasContentDescription("添加上下文与操作") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                        }
                        ui.onNodeWithContentDescription("添加上下文与操作").performClick()
                        waitForText("生成工具链方案")
                        ui.onNodeWithText("生成工具链方案").performScrollTo().performClick()
                        waitForText("开始引导")
                        ui.waitForIdle()
                        capture("scheme-start")
                        assertEquals(0,server.requestCount)
                        ui.onNodeWithText("开始引导").performClick()
                        waitForText("使用 Termux")
                        val initial=checkNotNull(server.takeRequest(1,TimeUnit.SECONDS)).body.readUtf8()
                        assertTrue(initial.contains(publishSchemeTool))
                        assertFalse(JSONObject(initial).getJSONArray("tools").toString().contains("terminal_command"))
                        ui.mainClock.advanceTimeBy(1200)
                        ui.waitForIdle()
                        ui.onNodeWithText("使用 Termux").assertIsDisplayed()
                        capture("scheme-ask")
                        ui.onNodeWithText("使用 Termux").performClick()
                        ui.waitUntil(12000){server.requestCount>=2}
                        assertTrue(checkNotNull(server.takeRequest(1,TimeUnit.SECONDS)).body.readUtf8().contains("用户回答：使用 Termux"))
                        ui.onNodeWithContentDescription("消息").performTextInput("改为只运行 npm test")
                        ui.waitForIdle()
                        capture("scheme-steer")
                        ui.onNodeWithContentDescription("补充本轮要求").performClick()
                        ui.waitUntil(9000){server.requestCount>=3}
                        releaseOld.countDown()
                        val revised=checkNotNull(server.takeRequest(1,TimeUnit.SECONDS)).body.readUtf8()
                        val messages=JSONObject(revised).getJSONArray("messages")
                        assertTrue(messages.getJSONObject(messages.length()-1).getString("content").contains("只运行 npm test"))
                        assertFalse(revised.contains("outdated"))
                        waitForText("仅允许这次")
                        assertFalse(prefs.contains("scheme.catalog"))
                        ui.onNodeWithText("本对话内始终允许").assertDoesNotExist()
                        capture("scheme-review")
                        ui.onNodeWithText("仅允许这次").performClick()
                        ui.waitUntil(12000){prefs.getString("chat","").orEmpty().contains("已完成方案设计。")}
                        assertEquals("revised",prefs.getString("scheme.selection",""))
                        assertFalse(prefs.getString("scheme.catalog","").orEmpty().contains("outdated"))
                        assertTrue(prefs.getString("scheme.job","").isNullOrBlank())
                        assertEquals(4,server.requestCount)
                        waitForText("查看方案")
                        ui.waitForIdle()
                        capture("scheme-done")
                        ui.onNodeWithText("查看方案").performClick()
                        waitForText("运行")
                        ui.onNodeWithText("关闭").assertExists()
                        capture("scheme-chat-dialog")
                        ui.onNodeWithText("关闭").performClick()
                        ui.waitForIdle()
                        assertTrue(prefs.getString("scheme.job","").isNullOrBlank())
                        ui.onNodeWithContentDescription("消息").performTextInput("/scheme")
                        waitForText("生成工具链方案")
                        ui.onNodeWithText("生成工具链方案").performClick()
                        waitForText("开始引导")
                        ui.onNodeWithContentDescription("消息").performTextInput("生成另一个测试面板")
                        ui.waitForIdle()
                        ui.onNodeWithContentDescription("发送").performTouchInput {click()}
                        waitForText("仅允许这次")
                        ui.onNodeWithText("拒绝").performClick()
                        ui.waitUntil(12000){prefs.getString("chat","").orEmpty().contains("已保留原方案。")}
                        assertEquals("revised",prefs.getString("scheme.selection",""))
                        assertFalse(prefs.getString("scheme.catalog","").orEmpty().contains("rejected"))
                        ui.onNodeWithContentDescription("退出方案引导").performClick()
                        ui.waitForIdle()
                        ui.onNodeWithText("开始引导").assertDoesNotExist()
                    } catch(e:Throwable){
                        capture("scheme-error")
                        throw e
                    }finally{releaseOld.countDown()}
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
