package com.alky.aide

import com.alky.aide.engine.FlowKind
import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt in with -e flowProbe yes on a clean disposable AVD. Only the remote model is simulated. */
class FlowConversationTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val shelf = FlowShelf(context, "default")
    private val prefs = shelf.chat
    private val composer = hasContentDescription("消息")
    private val title = "周报巡检"
    private val idea = "核对周报，资料就绪则复核两遍并整理结果"
    private val original = "这条旧对话只用于检查隔离"
    private val draft = "尚未发送的个人草稿"
    private val initialText = "你 · $original\n\n助手 · 已记录旧内容"
    private val edited = "提取本周记录的要点"
    private val generated = """
        {"version":1,"name":"$title","steps":[
          {"kind":"prompt","id":"seed","title":"收集记录","prompt":"提取记录"},
          {"kind":"condition","id":"route","rule":"model","prompt":"材料是否齐全？{{last}}",
           "yes":[{"kind":"loop","id":"loop","repeat":2,"yes":[
             {"kind":"prompt","id":"verify","prompt":"复核 {{index}} 轮：{{last}}"}]}],
           "no":[{"kind":"prompt","id":"skip","prompt":"询问缺失项目"}]},
          {"kind":"condition","id":"done","rule":"contains","match":"已复核",
           "yes":[{"kind":"prompt","id":"summary","prompt":"第 {{round}} 条，整理结果"}]}
        ]}
    """.trimIndent()

    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val matches = ui.onAllNodes(matcher)
        ui.waitUntil(15000) { matches.fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        return matches.onFirst()
    }

    private fun type(field: SemanticsMatcher, text: String) {
        node(field).performTextReplacement(text)
        Espresso.closeSoftKeyboard()
        ui.waitForIdle()
    }

    private fun generateAndEdit(): String {
        type(composer, draft)
        node(hasText("工作流") or hasContentDescription("工作流")).performClick()
        node(hasContentDescription("AI 生成工作流")).performClick()
        type(hasSetTextAction(), idea)
        node(hasText("生成") and isEnabled()).performClick()
        node(hasText(title)).assertExists()
        assertFalse(shelf.ids().any { shelf.title(it) == title })
        node(hasText("保存") and isEnabled()).performClick()
        ui.waitUntil(6000) { shelf.ids().any { shelf.title(it) == title } }
        val id = shelf.ids().single { shelf.title(it) == title }
        assertEquals("", shelf.text(id))
        assertEquals("first", prefs.getString("chatThread", "first"))
        node(hasText("收集记录")).performClick()
        type(hasContentDescription("提示词") and hasSetTextAction(), edited)
        node(hasText("保存") and isEnabled()).performClick()
        ui.waitUntil(6000) { shelf.get(id)?.spec?.steps?.first()?.prompt == edited }
        return id
    }

    private fun execute(id: String, releaseReply: CountDownLatch) {
        try {
            node(hasText("运行") and isEnabled()).performClick()
            ui.waitUntil(15000) { shelf.text(id).contains(edited) }
            node(hasText("正在执行")).assertExists()
            node(hasText("停止") and isEnabled()).assertExists()
        } finally {
            releaseReply.countDown()
        }
        ui.waitUntil(60000) {
            shelf.get(id)?.report?.state in setOf("success", "failed", "stopped")
        }
        val report = checkNotNull(shelf.get(id)?.report)
        assertEquals(report.toString(), "success", report.state)
        assertFalse(report.timed)
        assertEquals(5, report.sent)
        assertEquals(setOf("seed","route","loop","verify","done","summary"), report.cards.keys)
        assertTrue(report.cards.values.all { it.first == "success" })
        val history = shelf.text(id)
        val questions = chatLines(history).filter { it.text.startsWith("你 · ") }
        assertEquals(5, questions.size)
        assertEquals(5, questions.map {
            checkNotNull(prefs.getString("turn.$id.${it.offset}", null))
        }.distinct().size)
        assertTrue("周报已整理" in history && "询问缺失项目" !in history)
        assertEquals(initialText, shelf.text("first"))
        assertEquals(id, prefs.getString("chatThread", null))
        node(hasText("执行完成")).performClick()
        node(composer).assertExists()
        ui.onAllNodes(composer and hasText(draft)).assertCountEquals(0)
        type(composer, "再补充一句话")
        node(hasContentDescription("发送") and isEnabled()).performTouchInput { click() }
        ui.waitUntil(20000) { "已补充一句" in shelf.text(id) }
        node(hasContentDescription("对话历史") and isEnabled()).performClick()
        node(hasText(title)).assertExists()
        node(hasText(original)).performClick()
        node(composer and hasText(draft)).assertExists()
        assertEquals(initialText, prefs.getString("chat", null))
        node(hasContentDescription("对话历史") and isEnabled()).performClick()
        node(hasText(title)).performClick()
        ui.waitUntil(8000) { prefs.getString("chatThread", null) == id }
        assertTrue("已补充一句" in prefs.getString("chat", "").orEmpty())
    }

    @Test fun createAndRunFromAnExistingChat() {
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("flowChatProbe")=="yes")
        check(!prefs.contains("url") && !prefs.contains("chat") && shelf.ids().isEmpty())
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder()
                .addTrustedCertificate(cert.certificate).build().sslSocketFactory())
            MockWebServer().use { server ->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),false)
                val messages=listOf(call(createFlowTool,JSONObject().put("spec",generated)))+
                    listOf("已保存流程","材料齐全","YES","第一版","已复核两次","周报已整理").map {msg("assistant",it)}
                for(message in messages)server.enqueue(MockResponse().setBody(JSONObject()
                    .put("choices",JSONArray().put(JSONObject().put("message",message))).toString()))
                server.start()
                val thread=java.util.UUID.randomUUID().toString()
                val other=shelf.create(FlowSpec("之前的流程",listOf(FlowNode(prompt="不应执行"))),thread)
                prefs.edit().putString("url",server.url("/v1").toString()).putString("model","fixture")
                    .putString("chatModel","fixture").putString("modelEngine",ModelEngine.Native.name)
                    .putString("chatSuggestions","关").putString("taskAlerts","关").putBoolean("execution.auto",true)
                    .putString("chatThread",thread).putString("chat",initialText).commit()
                context.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
                ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                    type(composer,"把刚才的步骤创建为工作流。"+idea)
                    node(hasContentDescription("发送") and isEnabled()).performClick()
                    node(hasText("查看工作流")).assertExists()
                    val id=shelf.ids().single {shelf.title(it)==title}
                    val flow=checkNotNull(shelf.get(id))
                    assertEquals(thread,flow.thread)
                    assertEquals("off",flow.schedule.kind)
                    assertNull(flow.report)
                    node(hasText("运行") and isEnabled()).performClick()
                    ui.waitUntil(60000){shelf.get(id)?.report?.state in setOf("success","failed","stopped")}
                    val report=checkNotNull(shelf.get(id)?.report)
                    assertEquals(report.toString(),"success",report.state)
                    assertEquals(5,report.sent)
                    assertNull(shelf.get(other)?.report)
                    assertEquals(thread,prefs.getString("chatThread",null))
                    assertEquals("",shelf.text(id))
                    assertTrue(shelf.text(thread).let {it.startsWith(initialText) && "周报已整理" in it && "询问缺失项目" !in it})
                    assertFalse(prefs.contains("workflow.name.$thread"))
                    assertEquals(messages.size,server.requestCount)
                    for(index in messages.indices){
                        val request=JSONObject(checkNotNull(server.takeRequest(3,TimeUnit.SECONDS)).body.readUtf8())
                        assertEquals(index<2,createFlowTool in request.optJSONArray("tools")?.toString().orEmpty())
                    }
                    node(hasContentDescription("工作流") or hasText("工作流")).performClick()
                    node(hasText("执行完成")).assertExists()
                    node(hasContentDescription("新建步骤")).performClick()
                    node(hasText("卡片")).assertExists()
                    node(hasTextExactly("条件")).performClick()
                    node(hasText("循环次数")).performClick()
                    node(hasText("添加") and isEnabled()).performClick()
                    ui.waitUntil(5000){shelf.get(id)?.spec?.steps?.last()?.kind==FlowKind.Loop}
                    assertEquals(thread,shelf.get(id)?.thread)
                }
            }
        } finally { HttpsURLConnection.setDefaultSSLSocketFactory(tls) }
    }

    @Test fun generatedFlowEditsRoutesAndContinuesInAnOrdinaryChat() {
        assumeTrue(Build.HARDWARE == "ranchu" && InstrumentationRegistry.getArguments().getString("flowProbe") == "yes")
        check(!prefs.contains("url") && !prefs.contains("chat") && shelf.ids().isEmpty())
        check(context.getSharedPreferences("projects", 0).getString("active", "default") == "default")
        val tls = HttpsURLConnection.getDefaultSSLSocketFactory()
        val releaseReply = CountDownLatch(1)
        val replies = listOf(generated, "材料齐全", "YES", "第一版", "已复核两次", "周报已整理", "已补充一句")
        try {
            val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder()
                .addTrustedCertificate(cert.certificate).build().sslSocketFactory())
            MockWebServer().use { server ->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
                server.dispatcher = object : Dispatcher() {
                    private val next = AtomicInteger()
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val index = next.getAndIncrement()
                        if (index == 1) releaseReply.await(30, TimeUnit.SECONDS)
                        val reply = replies.getOrNull(index) ?: return MockResponse().setResponseCode(400)
                        val choice = JSONObject().put("message", msg("assistant", reply))
                        return MockResponse().setBody(JSONObject().put("choices", JSONArray().put(choice)).toString())
                    }
                }
                server.start()
                prefs.edit().putString("url", server.url("/v1").toString()).putString("model", "fixture")
                    .putString("chatModel","fixture").putString("modelEngine", ModelEngine.Native.name)
                    .putString("chatSuggestions","关").putString("taskAlerts","关")
                    .putString("chatThread", "first").putString("chat", initialText).commit()
                context.getSharedPreferences("first-run", 0).edit().putBoolean("complete", true).commit()
                ActivityScenario.launch<Studio>(Intent(context, Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                    val id = generateAndEdit()
                    assertEquals(1, server.requestCount)
                    execute(id, releaseReply)
                    assertEquals(replies.size, server.requestCount)
                    val expected = listOf(idea, edited, "材料是否齐全？材料齐全", "复核 1 轮：材料齐全",
                        "复核 2 轮：第一版", "第 5 条，整理结果", "再补充一句话")
                    for ((index, text) in expected.withIndex()) {
                        val raw = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS)).body.readUtf8()
                        assertFalse(draft in raw || original in raw)
                        val body = JSONObject(raw)
                        if (index == 0) assertEquals(0, body.optJSONArray("tools")?.length() ?: 0)
                        val lines = body.getJSONArray("messages")
                        val user = (0 until lines.length()).map { lines.getJSONObject(it) }.last { it.optString("role") == "user" }
                        assertTrue("第 $index 次请求缺少 $text", text in user.optString("content"))
                        if (index > 0) assertFalse(idea in raw)
                    }
                }
            }
        } finally {
            releaseReply.countDown()
            HttpsURLConnection.setDefaultSSLSocketFactory(tls)
        }
    }
}
