package com.alky.aide

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Disposable AVD only. The host passes a one-use connection file over stdin. */
class LiveContextTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs=ctx.getSharedPreferences("studio",0)
    private val args=InstrumentationRegistry.getArguments()
    private fun node(m:SemanticsMatcher):SemanticsNodeInteraction {
        val nodes=ui.onAllNodes(m)
        ui.waitUntil(20000){nodes.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return nodes.onFirst()
    }
    private fun press(s:String)=node(hasContentDescription(s) or hasText(s)).performClick()
    private fun log(s:String)=File(ctx.cacheDir,"context-report").appendText(s+"\n")
    private fun slot()=requestSlot("default",prefs.getString("chatThread","first")!!)
    private fun ask(index:Int,text:String): SentRequest {
        val previous=prefs.getString("chat","").orEmpty()
        val start=SystemClock.elapsedRealtime()
        node(hasContentDescription("消息")).performTextReplacement(text)
        node(hasContentDescription("发送") and isEnabled()).performTouchInput {click()}
        val approvals=ui.onAllNodesWithText("仅允许这次")
        var grants=0
        ui.waitUntil(160000){
            if(approvals.fetchSemanticsNodes().isNotEmpty() && index==2 &&
                ui.onAllNodes(hasText("tasks.md",substring=true)).fetchSemanticsNodes().isNotEmpty()){
                check(++grants<=1)
                approvals.onFirst().performClick()
                SystemClock.sleep(300)
            }
            val delta=prefs.getString("chat","").orEmpty().removePrefix(previous)
            delta.contains("助手 · ") && ui.onAllNodesWithContentDescription("停止").fetchSemanticsNodes().isEmpty()
        }
        val elapsed=SystemClock.elapsedRealtime()-start
        val result=runBlocking { LastRequests.load(ctx,slot()) }
        log("reply $index recorded="+(result!=null))
        val u=checkNotNull(result?.usage)
        val p=checkNotNull(u.parts)
        log("turn=$index ms=$elapsed bytes="+result.bytes.size+" input="+(p.input+p.cached)+
            " cached="+(if(u.cacheReported)p.cached else -1)+" output="+(p.output+p.reasoning)+" total="+u.used+
            " estimated="+u.estimated)
        check(!u.estimated && p.total==u.used)
        return result
    }

    private fun inspectRail(last:ContextUsage) {
        val timeline=ChatTimeline(prefs)
        val turns=timeline.rows.read(prefs.getString("chat","").orEmpty(),false).asReversed()
            .filter {it.role=="你"}.map {checkNotNull(timeline.readUsage(timeline.thread,it.offset))}
        check(turns.size==2 && turns.last().last.used==last.used)
        // The second turn includes both the call to list_files and the answer after its receipt.
        check(turns.last().parts.total>last.used)
        val sum=turns.first().parts+turns.last().parts
        val coverage=turns.first().coverage+turns.last().coverage
        val rail=node(hasContentDescription("对话时间线"))
        rail.performClick()
        node(hasText("对话累计")).assertIsDisplayed()
        fun checkTotals(p:TokenParts){
            node(hasStateDescription("%,d tokens".format(java.util.Locale.US,p.total))).assertExists()
            node(hasStateDescription("%,d".format(java.util.Locale.US,p.prompt))).assertExists()
            node(hasStateDescription("%,d".format(java.util.Locale.US,p.completion))).assertExists()
        }
        checkTotals(sum)
        coverage.rate?.let {node(hasText("%.1f%%".format(java.util.Locale.US,it*100))).assertExists()}
        log("rail overview="+sum.total+" input="+sum.prompt+" output="+sum.completion+
            " cacheHits="+coverage.hits+" reportedInput="+coverage.input+" partial="+coverage.partial)
        fun screenshot(name:String){
            if(args.getString("captureStats")=="yes")File(ctx.cacheDir,"rail-"+name+".png").outputStream().use {
                ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
        }
        screenshot("overview")
        rail.performSemanticsAction(SemanticsActions.SetProgress){check(it(1f))}
        node(hasText("第 2 轮")).assertIsDisplayed()
        checkTotals(turns.last().parts)
        log("rail turn2="+turns.last().parts.total+" latest="+last.used)
        screenshot("turn")
        press("第 2 轮")
        node(hasText("对话累计")).assertIsDisplayed()
        press("收起时间线")
    }

    private fun inspect(request:SentRequest) {
        val view=splitRequest(request.bytes.decodeToString())
        log("segments="+RequestSection.entries.joinToString(","){view.items(it).size.toString()})
        check(RequestSection.entries.all { view.items(it).isNotEmpty() })
        check(view.items(RequestSection.Attachments).any { "tasks.md" in it.text })
        check(view.items(RequestSection.Skills).any { "demo-brief" in it.text })
        check(view.items(RequestSection.Memory).any { "demo-units" in it.text })
        check(view.items(RequestSection.History).any { "青柠七号" in it.text })
        check(runBlocking { LastRequests.load(ctx,requestSlot("another","first")) }==null)
        press("设置")
        node(hasText(contextPage)).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        press("最后请求")
        node(hasText("%,d".format(request.usage!!.used))).assertIsDisplayed()
        node(hasText("请求内容 · 分段估算")).assertExists()
        if(args.getString("captureStats")=="yes"){
            File(ctx.cacheDir,"context-stats.png").outputStream().use {
                ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
        }
        node(hasText("附件") and hasClickAction()).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        node(hasText("tasks.md",substring=true)).assertExists()
        node(hasText("原始请求 JSON")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        node(hasText("JSON")).assertExists()
        node(hasContentDescription("下一页原文")).performSemanticsAction(SemanticsActions.OnClick)
        node(hasContentDescription("上一页原文")).assertIsEnabled()
        log("stage=inspected")
    }
    @Test fun realContext() {
        assumeTrue(Build.HARDWARE=="ranchu" && args.getString("contextProbe")=="yes")
        val engine=ModelEngine.valueOf(args.getString("engine")!!)
        check(!prefs.contains("url") && !prefs.contains("chat"))
        val file=File(ctx.cacheDir,"live-model.json")
        val conf=try {JSONObject(file.readText())} finally {file.delete()}
        val url=conf.getString("url")
        val model=conf.getString("model")
        val secret=conf.getString("key")
        require(url.startsWith("https://") && secret.isNotBlank())
        ModelSession().update(ctx,url,secret,true)
        prefs.edit().putString("url",url).putString("model",model).putString("chatModel",model)
            .putString("modelEngine",engine.name).putString("chatSuggestions","关").putString("taskAlerts","关")
            .putString("toolGroups","文件读取").putString(promptKey,"简洁回答，使用中文。").commit()
        ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        val lib=KnowledgeStore.shared(ctx)
        runBlocking {
            val seed=lib.current()
            lib.skills.update(seed.skillRevision){it.copy(enabled=true,automatic=false,
                entries=listOf(UserSkill("demo-brief","仅用于天气播报","使用天气简报格式")))}
            lib.memory.update(seed.memoryRevision){it.copy(enabled=true,automatic=false,
                entries=listOf(MemoryNote("demo-units","长度使用厘米")))}
            log("stage=runtime")
            if(engine==ModelEngine.Codex)withTimeout(360000){CodexRuntime.prepare(ctx).await()}
        }
        log("stage=ready")
        ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            val first=ask(1,"虚构测试代号是青柠七号。只回复收到，不调用工具。")
            log("stage=attach")
            press("添加上下文与操作")
            press("项目文件")
            press("tasks.md")
            val second=ask(2,"请先实际调用一次 list_files 确认 tasks.md 在项目内，再根据附件统计清单完成数，写出上轮代号。只回复代号和数量。")
            check(first.id!=second.id && second.engine==engine)
            val raw=second.bytes.decodeToString()
            check(secret !in raw && "青柠七号" in raw && "demo-brief" in raw && "demo-units" in raw)
            check("tasks.md" in raw && "统计清单完成数" in raw && "使用天气简报格式" !in raw)
            val sent=JSONObject(raw)
            check(sent.getJSONArray("tools").length()>0)
            val messages=sent.optJSONArray("messages") ?: sent.getJSONArray("input")
            check((0 until messages.length()).any { i->
                val item=messages.getJSONObject(i)
                (item.optString("role")=="tool" || item.optString("type")=="function_call_output") &&
                    "tasks.md" in item.toString()
            })
            log("stage=receipt")
            check("青柠七号" in prefs.getString("chat","").orEmpty().substringAfterLast("助手 · "))
            if(engine==ModelEngine.Codex)check(prefs.all.keys.count {k->k.startsWith("codex.remote.")}>=2)
            if(args.getString("verifyRail")=="yes")inspectRail(checkNotNull(second.usage))
            inspect(second)
            log("stage=verified")
        }
    }
}
