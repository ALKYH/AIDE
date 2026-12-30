package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Opt in on a clean shared-storage AVD. Only the model is simulated. */
class WorkspaceSelectionUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val ctx=instrumentation.targetContext

    private fun waitFor(matcher:SemanticsMatcher):SemanticsNodeInteraction {
        val nodes=ui.onAllNodes(matcher)
        ui.waitUntil(15000){nodes.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return nodes.onFirst()
    }

    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("deviceCapture")!="yes")return
        ui.waitForIdle()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(450)
        val frame=instrumentation.uiAutomation.takeScreenshot()
        try {
            File(ctx.getExternalFilesDir(null),"project-$name.png").outputStream().use {
                check(frame.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }finally{frame.recycle()}
    }

    private fun openPicker(){
        waitFor(hasContentDescription("添加上下文与操作") and isEnabled()).performClick()
        val pick=waitFor(hasText("从工作区选择"))
        ui.onNodeWithText("变更监控").assertDoesNotExist()
        ui.onNodeWithContentDescription("变更监控").assertDoesNotExist()
        pick.assertIsDisplayed().performClick()
        waitFor(hasContentDescription("取消选择")).assertIsDisplayed()
        waitFor(hasText("可跨目录多选文本文件")).assertIsDisplayed()
    }

    private fun selectAndRemove(base:String,keep:String,drop:String,draft:String){
        val composer=hasContentDescription("消息")
        val confirm=hasContentDescription("确认选择") and isEnabled()
        val row=hasContentDescription("已添加的附件")
        waitFor(composer).performTextInput(draft)
        openPicker()
        waitFor(hasText(drop) and hasClickAction()).assertIsOff().performClick()
        waitFor(confirm)
        waitFor(hasContentDescription("取消选择")).performClick()
        ui.waitUntil(5000){ui.onAllNodesWithContentDescription("取消选择").fetchSemanticsNodes().isEmpty()}
        waitFor(composer).assertTextContains(draft)
        ui.onNode(row).assertDoesNotExist()

        openPicker()
        waitFor(hasText(keep) and hasClickAction()).assertIsOff().performClick().assertIsOn()
        waitFor(hasText(drop) and hasClickAction()).assertIsOff().performClick().assertIsOn()
        waitFor(hasText("已选 2 个文件")).assertIsDisplayed()
        val done=waitFor(confirm)
        capture("choosing")
        done.performClick()
        ui.waitUntil(10000){ui.onAllNodesWithContentDescription("取消选择").fetchSemanticsNodes().isEmpty()}
        waitFor(composer).assertTextContains(draft)
        val retained=hasContentDescription("移除附件 $base/$keep")
        val removed=hasContentDescription("移除附件 $base/$drop")
        waitFor(row).performScrollToIndex(0)
        waitFor(retained).assertIsDisplayed()
        capture("chosen")
        waitFor(row).performScrollToIndex(1)
        waitFor(removed).performClick()
        ui.waitUntil(5000){ui.onAllNodes(removed).fetchSemanticsNodes().isEmpty()}
        waitFor(retained).assertIsDisplayed()
        waitFor(composer).assertTextContains(draft)
    }

    private fun sendAndApprove(server:MockWebServer):String {
        assertEquals(0,server.requestCount)
        waitFor(hasContentDescription("发送") and isEnabled()).performTouchInput {click()}
        val approve=ui.onAllNodesWithText("仅允许这次")
        var writeApproved=false
        ui.waitUntil(25000){
            if(approve.fetchSemanticsNodes().isNotEmpty()){
                if(server.requestCount==1)writeApproved=true
                approve.onFirst().performClick()
                ui.mainClock.advanceTimeBy(600)
            }
            server.requestCount==2
        }
        assertTrue("The selected file still needs write approval",writeApproved)
        waitFor(hasText("已修改 1 个文件")).assertIsDisplayed()
        val request=JSONObject(checkNotNull(server.takeRequest(2,TimeUnit.SECONDS)).body.readUtf8())
        val messages=request.getJSONArray("messages")
        return (0 until messages.length()).joinToString {messages.getJSONObject(it).optString("content")}
    }

    @Test fun cancelThenAttachTwoAndSendOnlyRetainedFile()=withDeviceDownloadsProbe("selectionProbe"){base,dir->
        val library=ctx.getSharedPreferences("projects",0)
        val settings=ctx.getSharedPreferences("studio",0)
        check(!library.contains("active") && !settings.contains("url"))
        val id=createDeviceProject(ctx,library,"选择验证")
        library.edit().putString("active",id).commit()
        val ws=Workspace(ctx,id)
        ws.preferences.edit().putString("deviceDirectory",base).commit()
        val journal=DeviceJournal(DeviceFiles(ws))
        ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        val keep=File(dir,"清单.txt")
        val drop=File(dir,"备注.txt")
        val path=base+"/"+keep.name
        val original="插图校对：待确认"
        val updated="插图校对：已完成"
        val privateNote="只保留在设备上的备注"
        val draft="请将清单里的插图校对标为已完成"
        keep.writeText(original)
        drop.writeText(privateNote)
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        try {
            val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder()
                .addTrustedCertificate(cert.certificate).build().sslSocketFactory())
            fun reply(m:JSONObject)=MockResponse().setBody(JSONObject().put("choices",
                JSONArray().put(JSONObject().put("message",m))).toString())
            val args=JSONObject().put("path",path).put("content",updated)
            val call=JSONObject().put("type","function").put("id","write-selected")
                .put("function",JSONObject().put("name","write_file").put("arguments",args.toString()))
            MockWebServer().use {server->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),false)
                server.start()
                server.enqueue(reply(msg("assistant","").put("tool_calls",JSONArray().put(call))))
                server.enqueue(reply(msg("assistant","已核对并更新清单。")))
                settings.edit().putString("url",server.url("/v1").toString()).putString("model","fixture")
                    .putString("chatModel","fixture").putString("modelEngine",ModelEngine.Native.name)
                    .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
                ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                    selectAndRemove(base,keep.name,drop.name,draft)
                    assertTrue(journal.recent().isEmpty())
                    val sent=sendAndApprove(server)
                    assertTrue(sent.contains(draft) && sent.contains(path) && sent.contains(original))
                    assertFalse(sent.contains(drop.name) || sent.contains(privateNote))
                    assertEquals(updated,keep.readText())
                    assertEquals(privateNote,drop.readText())
                    val event=journal.recent().single()
                    assertEquals(path,event.path)
                    assertEquals("write_file",event.author.tool)
                    assertEquals(event.id,journal.agentEvents(event.author.thread).single().id)
                    waitFor(hasText("工作区") or hasContentDescription("工作区")).performClick()
                    waitFor(hasContentDescription("变更监控")).performClick()
                    waitFor(hasText("变更监控")).assertIsDisplayed()
                    waitFor(hasText("1 个文件 · 1 次操作",substring=true)).assertIsDisplayed()
                    waitFor(hasText(keep.name) and hasClickAction()).assertIsDisplayed()
                    waitFor(hasContentDescription("选择文件加入对话") and isEnabled())
                    waitFor(hasText("监控文件")).performClick()
                    waitFor(hasContentDescription("移出监控 "+keep.name)).assertIsDisplayed()
                    waitFor(hasContentDescription("添加监控文件")).performClick()
                    waitFor(hasText(drop.name) and isToggleable()).performClick()
                    waitFor(hasContentDescription("确认选择") and isEnabled()).performClick()
                    waitFor(hasContentDescription("移出监控 "+drop.name)).assertIsDisplayed()
                    capture("monitor")
                    assertEquals(setOf(path,"$base/"+drop.name),MonitoredFiles(journal).paths().toSet())
                    assertEquals(1,journal.recent().size)
                    waitFor(hasContentDescription("移出监控 "+drop.name)).performClick()
                    ui.waitUntil(6000){ui.onAllNodesWithContentDescription("移出监控 "+drop.name).fetchSemanticsNodes().isEmpty()}
                    assertEquals(listOf(path),MonitoredFiles(journal).paths())
                    assertEquals(privateNote,drop.readText())
                    waitFor(hasContentDescription("选择文件加入对话") and isEnabled()).performClick()
                    waitFor(hasText(keep.name) and isToggleable()).assertIsOff().performClick()
                    ui.onNode(hasText(drop.name) and isToggleable()).assertDoesNotExist()
                    capture("inject")
                    waitFor(hasContentDescription("确认选择") and isEnabled()).performClick()
                    waitFor(hasContentDescription("移除附件 $path")).assertIsDisplayed()
                    waitFor(hasContentDescription("添加上下文与操作") and isEnabled()).performClick()
                    waitFor(hasText("从工作区选择")).performClick()
                    waitFor(hasText("监控文件")).performClick()
                    waitFor(hasText(keep.name) and isToggleable()).assertIsOn()
                    ui.onNodeWithContentDescription("添加监控文件").assertDoesNotExist()
                    ui.onNodeWithContentDescription("移出监控 "+keep.name).assertDoesNotExist()
                    capture("in-context")
                    waitFor(hasContentDescription("取消选择")).performClick()
                    waitFor(hasContentDescription("移除附件 $path")).assertIsDisplayed()
                    assertEquals(2,server.requestCount)
                    // The second turn injects the updated version, and a proposed write
                    // outside that selection must be refused before any approval sheet.
                    server.takeRequest(2,TimeUnit.SECONDS)
                    val outside=JSONObject().put("path","$base/"+drop.name).put("content","unrelated")
                    val attempt=JSONObject().put("type","function").put("id","write-outside")
                        .put("function",JSONObject().put("name","write_file").put("arguments",outside.toString()))
                    server.enqueue(reply(msg("assistant","").put("tool_calls",JSONArray().put(attempt))))
                    server.enqueue(reply(msg("assistant","已确认本轮范围。")))
                    waitFor(hasContentDescription("消息")).performTextInput("核对这份文件")
                    waitFor(hasContentDescription("发送") and isEnabled()).performTouchInput {click()}
                    val approval=ui.onAllNodesWithText("仅允许这次")
                    ui.waitUntil(20000){
                        if(server.requestCount==2 && approval.fetchSemanticsNodes().isNotEmpty()){
                            approval.onFirst().performClick()
                            ui.mainClock.advanceTimeBy(500)
                        }
                        server.requestCount==4
                    }
                    val second=JSONObject(checkNotNull(server.takeRequest(2,TimeUnit.SECONDS)).body.readUtf8())
                        .getJSONArray("messages").toString()
                    assertTrue(second.contains(updated))
                    assertFalse(second.contains(drop.name) || second.contains(privateNote))
                    val denial=JSONObject(checkNotNull(server.takeRequest(2,TimeUnit.SECONDS)).body.readUtf8()).getJSONArray("messages")
                    assertTrue(denial.getJSONObject(denial.length()-1).getString("content").contains(uiString(R.string.wb_select_target)))
                    assertEquals(privateNote,drop.readText())
                    assertEquals(1,journal.recent().size)
                }
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(tls)}
    }
}
