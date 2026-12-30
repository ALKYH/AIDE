package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in, pristine test AVD only. Real Native HTTP, permission sheets and
 * shared storage. Only the remote model's responses are deterministic. */
class DeviceAgentUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext

    private fun waitFor(matcher:SemanticsMatcher):SemanticsNodeInteraction {
        val nodes=ui.onAllNodes(matcher)
        ui.waitUntil(15000){nodes.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return nodes.onFirst()
    }

    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("deviceCapture")!="yes")return
        ui.waitForIdle()
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(450)
        val frame=instrumentation.uiAutomation.takeScreenshot()
        try {
            File(ctx.getExternalFilesDir(null),"project-$name.png").outputStream().use {
                check(frame.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }finally{frame.recycle()}
    }

    private fun inspectTrackedWrite(){
        waitFor(hasText("工作区") or hasContentDescription("工作区")).performClick()
        waitFor(hasContentDescription("变更监控")).assertIsDisplayed().performClick()
        waitFor(hasText("变更监控")).assertIsDisplayed()
        val file=waitFor(hasText("清单.txt") and hasClickAction())
        capture("impact")
        val calls=waitFor(hasText("本轮工具 · 3 次"))
        calls.performClick()
        waitFor(hasText("已完成")).assertIsDisplayed()
        waitFor(hasText("失败")).assertIsDisplayed()
        capture("impact-tools")
        calls.performClick()
        file.performClick()
        // An individual operation must start from the re-read data, not the
        // first model proposal or the initial untracked version on disk.
        waitFor(hasText("外部数据")).assertIsDisplayed()
        waitFor(hasText("外部数据和新提议")).assertIsDisplayed()
        ui.onNodeWithText("旧提议").assertDoesNotExist()
        ui.onNodeWithText("原始数据").assertDoesNotExist()
        capture("impact-diff")
        waitFor(hasContentDescription("关闭差异")).performClick()
        waitFor(hasText("对话") or hasContentDescription("对话")).performClick()
        waitFor(hasContentDescription("撤销本轮"))
    }

    @Test fun concurrentWriteDuringApprovalThenReadRetryAndUndo(){
        assumeTrue(Build.HARDWARE=="ranchu" && Build.VERSION.SDK_INT>=30 && Environment.isExternalStorageManager()
            && InstrumentationRegistry.getArguments().getString("deviceAgentProbe")=="yes")
        val library=ctx.getSharedPreferences("projects",0)
        val settings=ctx.getSharedPreferences("studio",0)
        check(!library.contains("active") && !settings.contains("url"))
        val label="QA-"+UUID.randomUUID()
        val dir=File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),label)
        check(dir.mkdir())
        val current=File(dir,"清单.txt")
        val base="primary/Documents/$label"
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        try {
            current.writeText("原始数据")
            val id=createDeviceProject(ctx,library,"竞态验证")
            library.edit().putString("active",id).commit()
            val ws=Workspace(ctx,id)
            ws.preferences.edit().putString("deviceDirectory",base).commit()
            val journal=DeviceJournal(DeviceFiles(ws))
            ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
            val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder()
                .addTrustedCertificate(cert.certificate).build().sslSocketFactory())
            fun reply(m:JSONObject)=MockResponse().setBody(JSONObject().put("choices",
                JSONArray().put(JSONObject().put("message",m))).toString())
            fun call(op:String,body:String?=null):MockResponse {
                val args=JSONObject().put("action",op).put("path","清单.txt")
                if(body!=null)args.put("content",body)
                return reply(msg("assistant","").put("tool_calls",JSONArray().put(JSONObject()
                    .put("type","function").put("id",UUID.randomUUID().toString())
                    .put("function",JSONObject().put("name","filesystem").put("arguments",args.toString())))))
            }
            MockWebServer().use {server->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),false)
                server.start()
                server.enqueue(reply(msg("assistant","收到问候。")))
                server.enqueue(call("write","旧提议"))
                server.enqueue(call("read"))
                server.enqueue(call("write","外部数据和新提议"))
                server.enqueue(reply(msg("assistant","已重新核对并更新。")))
                settings.edit().putString("url",server.url("/v1").toString()).putString("model","fixture")
                    .putString("chatModel","fixture").putString("modelEngine",ModelEngine.Native.name)
                    .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
                ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                    // Browsing a folder must not grant an unrelated chat access to it.
                    waitFor(hasText("工作区") or hasContentDescription("工作区")).performClick()
                    waitFor(hasText("清单.txt")).assertIsDisplayed()
                    waitFor(hasText("对话") or hasContentDescription("对话")).performClick()
                    waitFor(hasContentDescription("消息")).performTextInput("你好")
                    ui.onNodeWithContentDescription("发送").performTouchInput {click()}
                    ui.waitUntil(15000){server.requestCount==1}
                    val chat=JSONObject(checkNotNull(server.takeRequest(2,TimeUnit.SECONDS)).body.readUtf8())
                    val messages=chat.getJSONArray("messages").toString()
                    assertFalse(messages.contains(label))
                    assertFalse(messages.contains("清单.txt"))
                    waitFor(hasContentDescription("添加上下文与操作") and isEnabled())
                    waitFor(hasText("工作区") or hasContentDescription("工作区")).performClick()
                    waitFor(hasContentDescription("工作区助手")).performClick()
                    waitFor(hasContentDescription("询问当前工作区")).performTextInput("更新当前目录的清单")
                    waitFor(hasContentDescription("发送工作区消息")).performTouchInput {click()}
                    val approve=ui.onAllNodesWithText("仅允许这次")
                    ui.waitUntil(18000){approve.fetchSemanticsNodes().isNotEmpty()}
                    current.writeText("外部数据")
                    approve.onFirst().performClick()
                    ui.waitUntil(20000){
                        if(approve.fetchSemanticsNodes().isNotEmpty() && server.requestCount>2){
                            approve.onFirst().performClick()
                            ui.mainClock.advanceTimeBy(600)
                        }
                        server.requestCount==5
                    }
                    waitFor(hasContentDescription("查看完整对话")).performClick()
                    waitFor(hasText("已修改 1 个文件")).assertIsDisplayed()
                    val requests=List(4){JSONObject(checkNotNull(server.takeRequest(2,TimeUnit.SECONDS)).body.readUtf8())}
                    val tools=requests.first().getJSONArray("tools")
                    val registry=(0 until tools.length()).map {tools.getJSONObject(it).getJSONObject("function")}
                    val files=registry.single {it.getString("name")=="filesystem"}
                    val actions=files.getJSONObject("parameters").getJSONObject("properties")
                        .getJSONObject("action").getJSONArray("enum")
                    assertTrue((0 until actions.length()).any {actions.getString(it)=="write"})
                    assertFalse(registry.any {it.getString("name") in setOf("build","build_apk")})
                    assertTrue(requests.first().getJSONArray("messages").toString().contains(label))
                    fun receipt(index:Int)=requests[index].getJSONArray("messages").let {all->
                        (0 until all.length()).map {all.getJSONObject(it)}.last {it.getString("role")=="tool"}.getString("content")
                    }
                    assertTrue(receipt(1),receipt(1).contains("修改"))
                    assertEquals("外部数据",receipt(2))
                    assertEquals("外部数据和新提议",current.readText())
                    val record=journal.recent().single()
                    assertEquals("$base/清单.txt",record.path)
                    assertEquals("外部数据",journal.images(record.id).first!!.decodeToString())
                    assertEquals(record.id,journal.agentEvents(record.author.thread).single().id)
                    inspectTrackedWrite()
                    ui.onAllNodesWithContentDescription("撤销本轮").onLast().performClick()
                    ui.waitUntil(8000){ui.onAllNodesWithText("本轮已撤销").fetchSemanticsNodes().isNotEmpty()}
                    assertEquals("外部数据",current.readText())
                    assertTrue(journal.net().isEmpty())
                    val tracked=journal.agentEvents(record.author.thread).single()
                    assertEquals(record.id,tracked.id)
                    assertTrue(tracked.undone)
                    waitFor(hasContentDescription("添加上下文与操作") and isEnabled()).performClick()
                    waitFor(hasText("添加附件")).assertIsDisplayed()
                    waitFor(hasText("添加文件夹")).assertIsDisplayed()
                    ui.onNodeWithText("项目文件").assertDoesNotExist()
                    ui.onNodeWithText("变更监控").assertDoesNotExist()
                    androidx.test.espresso.Espresso.pressBack()
                    waitFor(hasText("工作区") or hasContentDescription("工作区")).performClick()
                    waitFor(hasText("变更监控")).assertIsDisplayed()
                    waitFor(hasText("全部已撤销")).assertIsDisplayed()
                    capture("impact-undo")
                }
            }
        }finally{
            HttpsURLConnection.setDefaultSSLSocketFactory(tls)
            current.delete()
            dir.delete()
        }
    }
}
