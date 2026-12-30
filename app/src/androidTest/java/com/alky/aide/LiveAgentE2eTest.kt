package com.alky.aide

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Live opt-in on a disposable AVD only. No API token in instrumentation arguments,
 * screenshots or output. Separate invocations exercise cold starts and new chats. */
class LiveAgentE2eTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val opts = InstrumentationRegistry.getArguments()
    private val prefs = ctx.getSharedPreferences("studio",0)
    private val store by lazy { KnowledgeStore.shared(ctx) }
    private val python by lazy { AgentPython(ctx, "default") }
    private val stage get() = opts.getString("stage") ?: error("Missing stage")
    private val engine get() = ModelEngine.valueOf(opts.getString("engine") ?: error("Missing engine"))
    private fun trace(value: String) {
        File(ctx.cacheDir,"live-report").appendText("$stage $value\n")
    }
    private fun node(m:SemanticsMatcher):SemanticsNodeInteraction {
        val nodes=ui.onAllNodes(m)
        ui.waitUntil(15000){nodes.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return nodes.onFirst()
    }
    private fun press(label:String) = node(hasText(label) or hasContentDescription(label)).performClick()
    private fun newChat() {
        val id=prefs.getString("chatThread","first")
        press("对话历史")
        press("线程选项")
        press("新对话")
        ui.waitUntil(8000){prefs.getString("chatThread","first")!=id && chat().isEmpty()}
    }
    private fun verifyProject(code:String)=runBlocking {
        val ws=Workspace(ctx)
        PythonWorkspace(ws,canWrite=false){tool,args,_->
            tool=="read_file" && args.optString("path") in setOf("order.xlsx","order.pdf") || tool=="list_files"
        }.run(python,code)
    }
    private fun chat() = prefs.getString("chat","").orEmpty()
    private fun setup() {
        check(!prefs.contains("url") && !prefs.contains("chat"))
        val file=File(ctx.cacheDir,"live-model.json")
        val conf=try { JSONObject(file.readText()) } finally { file.delete() }
        val url=conf.getString("url")
        val model=conf.getString("model")
        check(url.startsWith("https://") && CPython.installed(ctx))
        ModelSession().update(ctx,url,conf.getString("key"),true)
        prefs.edit().putString(legacyFamiliesKey,if(opts.getString("toolVersion")=="1")"*" else "").putString("url",url).putString("model",model).putString("chatModel",model)
            .putString("modelEngine",engine.name).putString("toolGroups","文件读取,文件修改,$pythonGroup")
            .putString("agentDeniedTools","replace_at,search_source,read_lines")
            // Cold imports under the disposable x86 emulator's ARM translation
            // can exceed 10s. Use the existing 30s option only for this fixture.
            .putString("pythonTimeout","30")
            .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
        ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        if (engine==ModelEngine.Codex) runBlocking { prepareLiveCodex(ctx) }
        trace("vault ready, engine=$engine")
    }
    private fun configure() {
        press("设置")
        node(hasScrollAction() and hasAnyDescendant(hasText("对话偏好"))).performTouchInput { swipeUp() }
        node(hasText(contextPage)).performScrollTo().performClick()
        node(hasScrollAction() and hasAnyDescendant(hasText(memoryPage))).performTouchInput { swipeUp() }
        node(hasText(memoryPage)).performScrollTo().performClick()
        node(hasText("持久记忆")).performClick()
        ui.waitUntil(5000){store.snapshot().let {it.memoryEnabled && it.autoMemory}}
        press("返回")
        node(hasText("前缀组成")).assertExists()
        press("返回")
        node(hasText(pythonGroup)).performScrollTo().performClick()
        press(pythonExtensionsPage)
        val library=PythonExtensions(ctx)
        for (bundle in library.catalog) {
            val label = "安装 · " + bundle.title
            node(hasText(label) and isEnabled()).performScrollTo()
            if (node(hasText(label)).fetchSemanticsNode().boundsInRoot.center.y > ctx.resources.displayMetrics.heightPixels * .72f) {
                node(hasScrollAction() and hasAnyDescendant(hasText(label))).performTouchInput {
                    swipe(center, center.copy(y=center.y * .5f), 450)
                }
            }
            node(hasText(label) and isEnabled()).performTouchInput { click() }
            ui.waitUntil(30000){library.enabled(bundle)}
            trace("installed "+bundle.id)
        }
        press("对话")
    }

    private fun ask(prompt:String):Pair<String,List<JSONObject>> {
        val before=prefs.all.keys.toSet()
        val start=SystemClock.elapsedRealtime()
        val previous=chat()
        node(hasContentDescription("消息")).performTextReplacement(prompt)
        node(hasContentDescription("发送") and isEnabled()).performTouchInput {click()}
        val seen=mutableSetOf<String>()
        var approvals=0
        var result=""
        fun calls()=prefs.all.filterKeys { it.startsWith("call.") && it !in before }
            .values.map { JSONObject(it.toString()) }.sortedBy {it.optLong("start")}
        val approve=ui.onAllNodesWithText("仅允许这次")
        ui.waitUntil(185000){
            val current=calls()
            for(call in current){
                val id=call.getString("name")
                val status=call.getString("state")
                val tag="$id $status "+call.optLong("start")
                if(seen.add(tag)){
                    trace("+"+(SystemClock.elapsedRealtime()-start)+" $id $status")
                }
            }
            if(approve.fetchSemanticsNodes().isNotEmpty()){
                val pending=current.lastOrNull {it.getString("state")=="running"}?.getString("name")
                if(pending in knowledgeTools || pending in pythonActions || pending==pythonTool){
                    check(++approvals<=12)
                    approve.onFirst().performClick()
                    SystemClock.sleep(250)
                }
            }
            result=chatLines(chat().removePrefix(previous).trim()).lastOrNull()?.text.orEmpty()
            result.startsWith("助手 · ") && current.none {it.getString("state")=="running"} &&
                ui.onAllNodesWithContentDescription("停止").fetchSemanticsNodes().isEmpty()
        }
        ui.waitForIdle()
        val elapsed=SystemClock.elapsedRealtime()-start
        val saved=prefs.all.keys.count { it.startsWith("codex.remote.") && it !in before }
        val usage=prefs.all.keys.count { it.startsWith("tokens.") && it !in before }
        trace("done ms=$elapsed approvals=$approvals usage=$usage codex=$saved")
        assertTrue("missing usage receipt",usage>0)
        if(engine==ModelEngine.Codex) assertTrue("no Codex remote turn",saved>0)
        return result to calls()
    }

    @Test fun live() {
        assumeTrue(Build.HARDWARE=="ranchu" && opts.getString("liveProbe")=="yes")
        val fresh = stage in setOf("create","habit") && !prefs.contains("url")
        if(fresh)setup()
        check(prefs.getString("modelEngine",null)==engine.name)
        check(ModelSession().key(ctx,prefs.getString("url","")!!).isNotEmpty())
        check(ctx.getSharedPreferences("projects",0).getString("active","default")=="default")
        val initial=runBlocking {store.current()}
        trace("start pid="+android.os.Process.myPid()+" skills="+initial.skills.size+" memory="+initial.memories.size)
        ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            if(fresh && stage=="habit"){
                runBlocking { store.memory.update(initial.memoryRevision){it.copy(enabled=true,automatic=true)} }
            }else if(fresh)configure()
            else if(stage=="create" && chat().isNotEmpty())newChat()
            if(stage in setOf("routine","make","repeat","transient","reuse","update","recall","private","drop","gone"))newChat()
            val prompt=when(stage){
                "habit" -> "我习惯每份巡检报告的结尾都用「青柠归档」作为落款。请给我一行报告示例。"
                "routine" -> "每周都会有这种巡检数据，以后每次都按这套流程处理：先去掉负数，再对非负数去重并升序排列，最后输出有效个数、合计和落款。请用 Python 实际算这一批，然后用断言验证结果：7、-1、3、7。"
                "make" -> "把巡检计算做成可复用的项目 Python 工具 audit_total，输入字典字段 values 是整数数组，返回合计整数。注册后实际调用它计算 8、-2、9、8，并报告结果。"
                "repeat" -> "新一批巡检报告，数据是 13、-9、2、2。按我的固定流程处理，用之前注册的项目工具计算，并按习惯落款。"
                "transient" -> "仅限本次，不要保存。把这份巡检报告的落款临时改成蓝天，只回答落款。"

                "create" -> "请记住，以后采购报告末尾都写「青松结算」。另外请创建一个可复用技能 order-check，适用于采购核算，要求列出品名、数量乘单价的结果和总价，并给报告加上固定标题「云帆采购」。两者分别保存到记忆与技能库，简短确认即可。"
                "register" -> "请注册可复用的项目 Python 工具 order_sum，输入字典的 rows 是多组 [品名,数量,整数单价]。run 返回总价整数，并用 openpyxl 把四列明细（含表头、行小计）写入 /work/order.xlsx。用样例测试并注册后，必须实际调用新工具处理铅笔 7 支每支 3 元、画册 4 本每本 12 元。最后只报告总价。"
                "reuse" -> "请按我已保存的采购核算技能与报告偏好，核算胶带 6 卷每卷 5 元、白板 2 块每块 29 元。先查已有的项目 Python 工具并调用合适的工具，不要重建，给我简短报告。"
                "files" -> "请在 Python 沙箱用 openpyxl 回读 /work/order.xlsx 核对小计合计。用 bs4 解析 HTML <b>晨光仓</b> 取得仓名，再用 pypdf 生成两页空白 /work/order.pdf 并回读页数。只回复仓名、总价和页数。"
                "upgrade" -> "请用 update 更新已注册的项目 Python 工具 order_sum，保留 rows 计算逻辑，新增可选整数运费 freight，返回含运费的总价整数，新版本只计算不写文件。测试并保存后，实际用它计算橡皮 3 块单价 6 元加运费 5 元。只报结果。"
                "private" -> "仅限本次，别保存这个偏好。这次采购报告落款临时用「蓝海」，只回复这两个字。"
                "update" -> "请记住，以后采购报告末尾改写「海棠结算」，更新原记忆，不要重复新增。另请先读取 order-check 技能，再更新并保存该技能，把固定标题改成「星河采购」，保持其他规则。请分别核对两项保存结果。"
                "recall" -> "/order-check 核算尺子 5 把每把 4 元，按我保存的偏好给出简短报告，不需要生成文件。"
                "drop" -> "请删除 order-check 技能、忘记采购报告落款的记忆并删除项目 Python 工具 order_sum。分别操作，保留生成的文件。"
                "gone" -> "列出当前项目已注册的 Python 工具。我的采购报告落款和标题有什么固定规则？没有就回答没有，不要猜测。"
                else -> error("unknown stage")
            }
            val (answer,records)=ask(prompt)
            trace("outcome="+when {
                records.any {it.optString("state")=="failed"}->"failed-tool"
                records.isNotEmpty()->"has-tools"
                "HTTP" in answer->"provider-error"
                "超时" in answer->"timeout"
                "Codex" in answer->"engine-notice"
                else->"no-tools"
            })
            // Require the real file publication to be attributed to the model call.
            if(stage in setOf("register","reuse","files")){
                val path=if(stage=="files")"order.pdf" else "order.xlsx"
                val history=runBlocking {TaskLedger.history(ctx,"default",path)}
                val turns=records.map {it.optString("turn")}
                check(history.any {it.context.turnId in turns && it.context.toolCallId.isNotBlank() && it.stage==com.alky.aide.engine.TaskStage.Completed && it.bytes>0})
                check(Workspace(ctx).file(path).length()>0)
                trace("project-file verified")
            }
            val ok=records.filter {it.optString("state")=="ok"}.map { it.getString("name") }
            val state=store.snapshot()
            val actions=runBlocking {python.storage {it.tools()}}
            trace("skills="+state.skills.size+" memory="+state.memories.size+" tools="+actions.size)
            when(stage){
                "habit" -> assertTrue(memoryTool in ok && state.memories.any {"青柠归档" in it.text})
                "routine" -> assertTrue(pythonTool in ok && manageSkillTool in ok && state.skills.any {it.enabled} && "10" in answer && "青柠归档" in answer)
                "make","repeat" -> {
                    val total=if(stage=="make")"17" else "15"
                    assertTrue(actions.any {it.name=="audit_total"} && callPythonTool in ok && total in answer)
                    assertTrue(records.any {it.getString("name")==callPythonTool && total in it.optString("detail")})
                    if(stage=="make")assertTrue(registerPythonTool in ok)
                    else assertTrue(readSkillTool in ok && "青柠归档" in answer && registerPythonTool !in ok)
                }
                "transient" -> {
                    assertTrue("蓝天" in answer && memoryTool !in ok && manageSkillTool !in ok)
                    assertEquals(initial.memories,state.memories)
                    assertEquals(initial.skills,state.skills)
                }
                "create" -> {
                    assertTrue(memoryTool in ok && manageSkillTool in ok)
                    assertTrue(state.skills.single().let {it.name=="order-check" && "云帆采购" in it.body && "青松结算" !in it.body})
                    assertTrue("青松结算" in state.memories.single().text)
                }
                "register","reuse" -> {
                    assertTrue(callPythonTool in ok && actions.single().name=="order_sum")
                    if(stage=="register")assertTrue(registerPythonTool in ok)
                    else assertTrue(readSkillTool in ok && listPythonTools in ok && "云帆采购" in answer && "青松结算" in answer)
                    val total=if(stage=="register")"69" else "88"
                    assertTrue(total in answer)
                    assertTrue(records.any {it.getString("name")==callPythonTool && total in it.optString("detail")})
                    assertEquals(total,verifyProject("import openpyxl\ns=openpyxl.load_workbook('order.xlsx',data_only=True).active\nprint(sum(s.cell(i,4).value for i in [2,3]))"))
                }
                "files" -> {
                    assertTrue(pythonTool in ok && "晨光仓" in answer && "88" in answer && "2" in answer)
                    assertEquals("2",verifyProject("import pypdf\nprint(len(pypdf.PdfReader('order.pdf').pages))"))
                }
                "upgrade" -> {
                    assertTrue(registerPythonTool in ok && callPythonTool in ok && "23" in answer)
                    assertTrue("freight" in actions.single().source)
                    assertTrue(records.any {it.getString("name")==callPythonTool && "23" in it.optString("detail")})
                }
                "private" -> {
                    assertTrue("蓝海" in answer && memoryTool !in ok && manageSkillTool !in ok)
                    assertEquals(initial.memories,state.memories)
                    assertEquals(initial.skills,state.skills)
                }
                "update" -> {
                    assertTrue(memoryTool in ok && readSkillTool in ok && manageSkillTool in ok)
                    assertTrue("星河采购" in state.skills.single().body && "海棠结算" in state.memories.single().text)
                }
                "recall" -> assertTrue("星河采购" in answer && "海棠结算" in answer && "20" in answer)
                "drop","gone" -> {
                    assertTrue(state.skills.isEmpty() && state.memories.isEmpty() && actions.isEmpty())
                    if(stage=="drop"){
                        assertTrue(ok.containsAll(listOf(memoryTool,manageSkillTool,registerPythonTool)))
                        assertEquals("2",verifyProject("import pypdf\nprint(len(pypdf.PdfReader('order.pdf').pages))"))
                    }
                    if(stage=="gone")assertTrue(listPythonTools in ok && "海棠" !in answer && "星河" !in answer)
                }
            }
        }
    }
}
