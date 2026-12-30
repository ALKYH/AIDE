package com.alky.aide

import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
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

/** Opt in on a clean AVD with -e knowledgeProbe yes. Only the remote model is simulated. */
class KnowledgeUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs=context.getSharedPreferences("studio",0)

    private fun node(matcher:SemanticsMatcher):SemanticsNodeInteraction {
        val matches=ui.onAllNodes(matcher)
        ui.waitUntil(15000){matches.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return matches.onFirst()
    }

    private fun newConversation(){
        val old=prefs.getString("chatThread","first")
        node(hasContentDescription("对话历史") and isEnabled()).performClick()
        node(hasContentDescription("线程选项")).performClick()
        node(hasText("新对话")).performClick()
        ui.waitUntil(8000){prefs.getString("chatThread","first")!=old && prefs.getString("chat","").isNullOrEmpty()}
    }

    private fun send(request:String){
        node(hasContentDescription("消息")).performTextInput(request)
        node(hasContentDescription("发送") and isEnabled()).performTouchInput {click()}
    }

    private fun awaitReply(reply:String){
        ui.waitUntil(20000){prefs.getString("chat","").orEmpty().contains(reply)}
    }

    private fun MockWebServer.reply(content:String,vararg calls:JSONObject){
        val answer=msg("assistant",content)
        if(calls.isNotEmpty())answer.put("tool_calls",JSONArray(calls.toList()))
        enqueue(MockResponse().setBody(JSONObject().put("choices",JSONArray().put(
            JSONObject().put("message",answer))).toString()))
    }

    private fun call(id:String,name:String,args:JSONObject)=JSONObject()
        .put("type","function").put("id",id)
        .put("function",JSONObject().put("name",name).put("arguments",args.toString()))

    private fun MockWebServer.request()=JSONObject(checkNotNull(takeRequest(3,TimeUnit.SECONDS)).body.readUtf8())
    private fun JSONObject.toolNames():Set<String>{
        val tools=getJSONArray("tools")
        return (0 until tools.length()).map {tools.getJSONObject(it).getJSONObject("function").getString("name")}.toSet()
    }

    private fun JSONObject.actions(name:String):Set<String>{
        val tools=getJSONArray("tools")
        val tool=(0 until tools.length()).map {tools.getJSONObject(it).getJSONObject("function")}
            .single {it.getString("name")==name}
        val actions=tool.getJSONObject("parameters").getJSONObject("properties").getJSONObject("action").getJSONArray("enum")
        return (0 until actions.length()).map(actions::getString).toSet()
    }

    private fun JSONObject.result(id:String):String {
        val history=getJSONArray("messages")
        return (0 until history.length()).map {history.getJSONObject(it)}
            .single {it.optString("role")=="tool" && it.optString("tool_call_id")==id}.getString("content")
    }

    @Test fun pythonRegistrationAndSettings() {
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("pythonProbe")=="yes")
        check(!prefs.contains("url") && !prefs.contains("chat"))
        check(CPython.installed(context))
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        try {
            val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder()
                .addTrustedCertificate(cert.certificate).build().sslSocketFactory())
            MockWebServer().use { server ->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),false)
                server.start()
                prefs.edit().putString("url",server.url("/v1").toString()).putString("model","fixture")
                    .putString("chatModel","fixture").putString("modelEngine",ModelEngine.Native.name)
                    .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
                context.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
                ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                    val action=PythonAction("double_value","将 n 翻倍","def run(args):\n    return args['n'] * 2","""{"n":3}""")
                    server.reply("",call("create","python",action.json().apply { remove("enabled") }.put("action","register")))
                    server.reply("",call("double","python",JSONObject().put("action","call").put("name",action.name).put("input","""{"n":21}""")))
                    server.reply("翻倍得到 42。")
                    send("创建一个可复用的倍增工具，再计算 21 的两倍")
                    node(hasText("仅允许这次")).performClick()
                    ui.waitUntil(15000){server.requestCount>=2}
                    node(hasText("仅允许这次")).performClick()
                    awaitReply("翻倍得到 42。")
                    assertTrue(server.request().actions("python").containsAll(setOf("register","update","delete","list","call")))
                    assertTrue("已注册" in server.request().result("create"))
                    assertTrue("42" in server.request().result("double"))
                    node(hasContentDescription("设置") or hasText("设置")).performClick()
                    node(hasText("对话偏好")).assertExists()
                    node(hasScrollAction() and hasAnyDescendant(hasText("对话偏好"))).performTouchInput { swipeUp() }
                    node(hasText(pythonGroup)).performScrollTo().performClick()
                    node(hasText(pythonExtensionsPage)).performScrollTo().performClick()
                    val version = context.packageManager.getPackageInfo(CPython.pkg, 0).versionName
                    node(hasText("CPython $version")).assertExists()
                    val update = ui.onNodeWithText("更新至 CPython ${CPython.version}")
                    if (version == CPython.version) update.assertDoesNotExist() else update.assertExists()
                    node(hasScrollAction() and hasAnyDescendant(hasText("运行组件"))).performTouchInput { swipeUp() }
                    node(hasText(action.name)).performScrollTo().assertIsDisplayed()
                    node(hasText("查看与编辑")).performScrollTo().performClick()
                    node(hasText("测试并保存")).assertExists()
                    node(hasText("移除工具")).performScrollTo().performClick()
                    node(hasText("移除")).performClick()
                    ui.waitUntil(5000){ui.onAllNodesWithText(action.name).fetchSemanticsNodes().isEmpty()}
                }
            }
        } finally { HttpsURLConnection.setDefaultSSLSocketFactory(tls) }
    }

    @Test fun approvedSkillAutomaticMemoryAndRevocationAcrossChats(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("knowledgeProbe")=="yes")
        check(!prefs.contains("url") && !prefs.contains("chat"))
        check(context.getSharedPreferences("projects",0).getString("active","default")=="default")
        val store=KnowledgeStore.shared(context)
        val initial=runBlocking {store.current()}
        check(initial.skills.isEmpty() && initial.memories.isEmpty())
        assertFalse(initial.memoryEnabled)
        runBlocking {store.memory.update(initial.memoryRevision){it.copy(enabled=true)}}
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        val name="weekly-notes"
        val description="整理周报并突出待办事项"
        val body="将未完成的工作放入单独的复核表格。"
        val key="summary-format"
        val preference="周报末尾用三行总结"
        val skill=JSONObject().put("action","create").put("name",name).put("description",description).put("body",body)
        val memory=JSONObject().put("action","remember").put("key",key).put("text",preference)
        try {
            val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            HttpsURLConnection.setDefaultSSLSocketFactory(HandshakeCertificates.Builder()
                .addTrustedCertificate(cert.certificate).build().sslSocketFactory())
            MockWebServer().use {server->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),false)
                server.start()
                prefs.edit().putString("url",server.url("/v1").toString()).putString("model","fixture")
                    .putString("chatModel","fixture").putString("modelEngine",ModelEngine.Native.name)
                    .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
                context.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
                ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {activity->
                    // Two mutations in one model response must not conflict with each other.
                    server.reply("",call("create","knowledge",skill.put("action","skill_create")),call("save","knowledge",memory))
                    server.reply("周报技能和偏好已保存。")
                    send("请记住以后$preference，并创建整理周报的技能。")
                    node(hasText("仅允许这次")).performClick()
                    awaitReply("周报技能和偏好已保存。")
                    assertTrue(server.request().actions("knowledge").containsAll(setOf("skill_create","remember")))
                    val receipt=server.request()
                    assertTrue(receipt.result("create").isNotBlank() && receipt.result("save").isNotBlank())
                    val saved=store.snapshot()
                    assertEquals(body,saved.skills.single().body)
                    assertEquals(preference,saved.memories.single().text)

                    // A new conversation cannot learn the preference from its transcript.
                    activity.recreate()
                    newConversation()
                    server.reply("",call("load","knowledge",JSONObject().put("action","skill_read").put("name",name)))
                    server.reply("已读取周报技能。")
                    send("能帮我整理周报吗？")
                    awaitReply("已读取周报技能。")
                    val discover=server.request()
                    assertTrue("skill_read" in discover.actions("knowledge"))
                    val contextData=discover.getJSONArray("messages").toString()
                    assertTrue(description in contextData && preference in contextData)
                    assertFalse(body in contextData)
                    assertTrue(body in server.request().result("load"))

                    newConversation()
                    server.reply("已使用周报技能。")
                    val draft="请列出要点"
                    val composer=hasContentDescription("消息")
                    node(composer).performTextInput(draft)
                    // This test exercises the skill picker, not IME animation.
                    // Finish the platform input transition before opening it.
                    androidx.test.espresso.Espresso.closeSoftKeyboard()
                    ui.waitForIdle()
                    fun chooseSkill(){
                        node(hasContentDescription("添加上下文与操作")).performClick()
                        node(hasText("工具")).performClick()
                        node(hasText(name)).performClick()
                        node(hasContentDescription("移除$name")).assertIsDisplayed()
                    }
                    chooseSkill()
                    node(hasContentDescription("移除$name")).performClick()
                    node(composer and hasText(draft)).assertExists()
                    chooseSkill()
                    node(hasContentDescription("发送") and isEnabled()).performTouchInput {click()}
                    awaitReply("已使用周报技能。")
                    val explicit=server.request().getJSONArray("messages").toString()
                    assertTrue(body in explicit && "请列出要点" in explicit)

                    fun selectRow(title:String) {
                        val row=node(hasText(title)).performScrollTo()
                        // The dock floats over the last part of the scrollable viewport.
                        if(row.fetchSemanticsNode().boundsInRoot.center.y > context.resources.displayMetrics.heightPixels*.78f) {
                            node(hasScrollAction() and hasAnyDescendant(hasText(title))).performTouchInput {
                                swipe(center,center.copy(y=center.y*.5f),450)
                            }
                        }
                        node(hasText(title)).performClick()
                    }
                    fun openContext() {
                        node(hasText("对话偏好")).assertExists()
                        selectRow(contextPage)
                        node(hasText("前缀组成")).assertExists()
                    }
                    fun openPage(title:String) {
                        openContext()
                        selectRow(title)
                        node(hasText(title+"设置")).assertExists()
                        ui.onNodeWithText(if(title==skillsPage)"新增记忆" else "新建技能").assertDoesNotExist()
                    }
                    fun back() {
                        node(hasContentDescription("返回")).performClick()
                        node(hasText("前缀组成")).assertExists()
                        node(hasContentDescription("返回")).performClick()
                        node(hasText("对话偏好")).assertExists()
                    }
                    fun settings(){node(hasContentDescription("设置") or hasText("设置")).performClick()}
                    fun chat(){node(hasContentDescription("对话") or hasText("对话")).performClick()}
                    fun inspect(reply:String):JSONObject {
                        chat()
                        newConversation()
                        server.reply(reply)
                        send("现在有哪些工具？")
                        awaitReply(reply)
                        return server.request()
                    }
                    settings()
                    openContext()
                    node(hasText("1 条简介")).assertExists()
                    node(hasText("1 条记忆")).assertExists()
                    node(hasText(discover.toolNames().size.toString()+" 个工具")).assertExists()
                    node(hasContentDescription(toolsPage+"占比",substring=true)).performClick()
                    selectRow("knowledge")
                    node(hasText("skill_read",substring=true) and hasText("parameters",substring=true)).assertExists()
                    node(hasContentDescription("返回")).performClick()
                    selectRow(promptPage)
                    node(hasText("You are AIDE",substring=true)).assertExists()
                    val extra="请优先给出结论"
                    node(hasSetTextAction()).performTextReplacement(extra)
                    androidx.test.espresso.Espresso.closeSoftKeyboard()
                    node(hasText("保存指令")).performScrollTo().performClick()
                    node(hasText("已保存")).assertExists()
                    assertEquals(extra,prefs.getString(promptKey,null))
                    back()
                    openPage(memoryPage)
                    node(hasText(key)).assertExists()
                    node(hasText("持久记忆") and isToggleable()).assertIsOn().performClick()
                    ui.waitUntil(5000){!store.snapshot().memoryEnabled}
                    assertTrue(store.snapshot().skillsEnabled)
                    back()
                    val skillsOnly=inspect("仅技能已开启。")
                    assertTrue(extra in skillsOnly.getJSONArray("messages").toString())
                    assertEquals(setOf("skill_read","skill_create","skill_update","skill_delete"),skillsOnly.actions("knowledge"))
                    assertTrue(description in skillsOnly.toString() && preference !in skillsOnly.toString())
                    settings()
                    openPage(skillsPage)
                    node(hasText("/$name")).assertExists()
                    node(hasText("自定义技能") and isToggleable()).assertIsOn().performClick()
                    ui.waitUntil(5000){!store.snapshot().skillsEnabled}
                    back()
                    openPage(memoryPage)
                    node(hasText("持久记忆") and isToggleable()).assertIsOff().performClick()
                    ui.waitUntil(5000){store.snapshot().memoryEnabled}
                    back()
                    val memoryOnly=inspect("仅记忆已开启。")
                    assertEquals(setOf("remember","update_memory","forget"),memoryOnly.actions("knowledge"))
                    assertTrue(preference in memoryOnly.toString() && description !in memoryOnly.toString())
                    settings()
                    openPage(memoryPage)
                    node(hasText("持久记忆") and isToggleable()).assertIsOn().performClick()
                    ui.waitUntil(5000){!store.snapshot().memoryEnabled}
                    back()
                    val disabled=inspect("已检查设置。")
                    assertTrue(disabled.toolNames().intersect(knowledgeTools+"knowledge").isEmpty())
                    val data=disabled.getJSONArray("messages").toString()
                    assertFalse(description in data || preference in data || body in data)
                    assertEquals(saved.skills,store.snapshot().skills)
                    assertEquals(saved.memories,store.snapshot().memories)
                    assertEquals(8,server.requestCount)

                    // Disabled entries stay editable. Removing an entry must not touch the other library.
                    settings()
                    openPage(memoryPage)
                    node(hasText("清空记忆")).performScrollTo()
                    node(hasScrollAction() and hasAnyDescendant(hasText(key))).performTouchInput { swipeUp() }
                    node(hasText(key)).performScrollTo().performClick()
                    node(hasText(preference) and hasSetTextAction()).performTextReplacement("只列三点")
                    node(hasText("只列三点") and hasSetTextAction()).assertExists()
                    androidx.test.espresso.Espresso.closeSoftKeyboard()
                    node(hasText("保存") and isEnabled()).performSemanticsAction(
                        androidx.compose.ui.semantics.SemanticsActions.OnClick
                    ) { assertTrue(it()) }
                    ui.waitUntil(5000){store.snapshot().memories.singleOrNull()?.text=="只列三点"}
                    back()
                    openPage(skillsPage)
                    selectRow("/$name")
                    node(hasText("删除")).performClick()
                    node(hasText("确认删除")).performClick()
                    ui.waitUntil(5000){store.snapshot().skills.isEmpty()}
                    assertEquals("只列三点",store.snapshot().memories.single().text)
                    back()
                    openPage(memoryPage)
                    node(hasScrollAction() and hasAnyDescendant(hasText(key))).performTouchInput { swipeUp() }
                    selectRow("清空记忆")
                    node(hasText("确认清空")).performClick()
                    ui.waitUntil(5000){store.snapshot().memories.isEmpty()}
                }
            }
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(tls)
            runBlocking {
                store.skills.update(store.current().skillRevision){LibraryState(enabled=true)}
                store.memory.update(store.current().memoryRevision){LibraryState(enabled=false)}
            }
        }
    }
}
