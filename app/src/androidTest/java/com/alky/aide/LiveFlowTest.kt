package com.alky.aide

import com.alky.aide.engine.FlowKind

import android.app.job.JobScheduler
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Paid, opt-in, synthetic data only. Use a fresh disposable AVD per engine. Each
 * stage has its own instrumentation process so timed runs cannot use Studio.
 * No model input, generated DSL, user data or credential goes into the report.
 */
class LiveFlowTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val test=InstrumentationRegistry.getInstrumentation()
    private val ctx=test.targetContext
    private val opts=InstrumentationRegistry.getArguments()
    private val shelf=FlowShelf(ctx,"default")
    private val prefs=shelf.chat
    private val marker=ctx.getSharedPreferences("live-flow",0)
    private val engine get()=ModelEngine.valueOf(checkNotNull(opts.getString("engine")))
    private val stage get()=opts.getString("stage").orEmpty()
    private val start=SystemClock.elapsedRealtime()
    private val elapsed get()=SystemClock.elapsedRealtime()-start
    private var step="guard"
    private val prompt="""
        请生成名为「清单巡检」的工作流，根列表严格只有以下两张卡。所有引号内提示词必须逐字保留。
        1. 提示词卡「检查项目」的提示词是「新一轮只读巡检。即使历史已经查过，本轮也必须重新实际调用一次 list_files 查看当前项目，禁止复用旧答案，不调用其他工具。看到 README.md 只回复 README.md，否则只回复 NONE。」
        2. 模型判断条件卡，rule 用 model，判断提示词为「上一条普通回复 {{last}} 是否包含 README.md 这个文件名？」。
        真分支只放一个重复 2 次的外层循环，循环体只放一个也重复 2 次的内层循环，内层循环体只有一张提示词卡「计数」，其提示词必须为「不用工具，仅回复 CHECK-{{round}}-{{index}}」。
        假分支只有一张提示词卡，提示词是「只回复 MISSING」。不要额外总结，不要把占位符替换为数字。
    """.trimIndent()

    private fun log(data:String){
        File(ctx.cacheDir,"live-flow-report").appendText("$stage $data ms=$elapsed\n")
    }

    private fun setup(){
        val file=File(ctx.cacheDir,"live-model.json")
        if(!marker.contains("engine")){
            check(!prefs.contains("url") && !prefs.contains("chat") && shelf.ids().isEmpty())
            val config=try {JSONObject(file.readText())}finally{file.delete()}
            val address=config.getString("url")
            val model=config.getString("model")
            check(address.startsWith("https://") && model.isNotBlank())
            ModelSession().update(ctx,address,config.getString("key"),true)
            // Instrumentation may terminate the process immediately after setup.
            check(ctx.getSharedPreferences("model-connection",0).edit().commit())
            check(ModelSession().key(ctx,address)==config.getString("key"))
            check(prefs.edit().putString("url",address).putString("model",model)
                .putString("chatModel",model).putString("modelEngine",engine.name)
                .putString("chatSuggestions","关").putString("taskAlerts","关")
                .putBoolean("execution.auto",true).putString("toolGroups","文件读取")
                .putString("agentDeniedTools","read_lines,search_source").commit())
            ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
            check(marker.edit().putString("engine",engine.name).commit())
        }else{
            file.delete()
            check(marker.getString("engine",null)==engine.name)
        }
        step="read-only"
        runBlocking {
            val knowledge=KnowledgeStore.shared(ctx)
            val state=knowledge.current()
            if(state.skillsEnabled)knowledge.skills.update(state.skillRevision){it.copy(enabled=false)}
            check(!knowledge.snapshot().memoryEnabled)
        }
        step="prepare"
        if(engine==ModelEngine.Codex)runBlocking{prepareLiveCodex(ctx)}
    }

    private fun press(match:SemanticsMatcher){
        val nodes=ui.onAllNodes(match)
        ui.waitUntil(25000){nodes.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        nodes.onFirst().performClick()
    }

    private fun workflowPage(){
        press(hasText("工作流") or hasContentDescription("工作流"))
    }

    private fun validate(flow:SavedFlow){
        step="structure"
        FlowDsl.validate(flow.spec)
        val steps=flow.spec.steps
        check(steps.size==2 && steps[0].kind==FlowKind.Prompt && "list_files" in steps[0].prompt)
        val route=steps[1]
        check(route.kind==FlowKind.Condition && route.rule=="model" && "{{last}}" in route.prompt)
        val outer=route.yes.single()
        val inner=outer.yes.single()
        check(listOf(outer,inner).all {it.kind==FlowKind.Loop && it.repeat==2})
        val count=inner.yes.single()
        check(count.kind==FlowKind.Prompt && "{{round}}" in count.prompt && "{{index}}" in count.prompt)
        check(route.no.single().kind==FlowKind.Prompt && "MISSING" in route.no.single().prompt)
    }

    private fun generate(){
        step="open-generator"
        workflowPage()
        press(hasContentDescription("AI 生成工作流"))
        ui.waitUntil(10000){shelf.ids().isNotEmpty()}
        val previous=shelf.ids()
        val field=ui.onAllNodes(hasSetTextAction())
        ui.waitUntil(10000){field.fetchSemanticsNodes().isNotEmpty()}
        field.onFirst().performTextReplacement(prompt)
        Espresso.closeSoftKeyboard()
        ui.waitForIdle()
        step="model-generation"
        val began=elapsed
        press(hasText("生成") and isEnabled())
        ui.waitForIdle()
        val preview=ui.onAllNodesWithText("编辑 DSL")
        ui.waitUntil(185000){
            preview.fetchSemanticsNodes().isNotEmpty() ||
                ui.onAllNodesWithText("预览").fetchSemanticsNodes().isNotEmpty() ||
                (ui.onAllNodesWithText("正在生成并校验…").fetchSemanticsNodes().isEmpty() &&
                    ui.onAllNodes(hasText("生成") and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty())
        }
        if(preview.fetchSemanticsNodes().isEmpty()){
            if(ui.onAllNodesWithText("预览").fetchSemanticsNodes().isNotEmpty())step="parse-generated-dsl"
            val hint=listOf("HTTP","timeout","timed out","connect","TLS","SSL","resolve","host","KeyStore","模型未返回","格式","服务","地址","密码","请先","密钥","401","403","404","429","500","502","503")
                .filter {ui.onAllNodesWithText(it,substring=true,ignoreCase=true).fetchSemanticsNodes().isNotEmpty()}
            log("hints="+hint.joinToString("-"){hintItem->when(hintItem){
                "模型未返回"->"empty"
                "格式"->"format"
                "服务"->"service"
                "地址"->"address"
                "密码","密钥"->"key"
                "请先"->"setup"
                else->hintItem
            }})
            error("no preview")
        }
        log("preview_ms="+(elapsed-began))
        step="save"
        press(hasText("保存") and isEnabled())
        ui.waitUntil(10000){shelf.ids().any {it !in previous}}
        val id=(shelf.ids()-previous.toSet()).single()
        val flow=checkNotNull(shelf.get(id))
        check(shelf.text(id).isEmpty() && flow.schedule.kind=="off")
        validate(flow)
        check(marker.edit().putString("id",id).commit())
        log("shape=condition-loop2-loop2")
    }

    private fun awaitReport(flow:SavedFlow,timed:Boolean):FlowReport {
        val deadline=elapsed+600000L
        var seen=0
        while(elapsed<deadline){
            val report=shelf.get(flow.id)?.report
            if(report!=null && report.time!=flow.report?.time && report.timed==timed &&
                report.state in setOf("success","failed","stopped"))return report
            val count=chatLines(shelf.text(flow.id)).count {it.text.startsWith("你 · ")}
            if(count>seen){seen=count;log("thread_turns=$count")}
            if(!timed){
                check(ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isEmpty())
            }
            SystemClock.sleep(350)
        }
        error("workflow timeout")
    }

    private fun runScheduled(flow:SavedFlow):FlowReport {
        check(FlowChatGate.host==null)
        val plan=FlowSchedule("interval",interval=60)
        val scheduler=checkNotNull(ctx.getSystemService(JobScheduler::class.java))
        fun job()=scheduler.allPendingJobs.singleOrNull {
            it.service.className==FlowJobService::class.java.name &&
                it.extras.getString("flow").orEmpty().endsWith("."+flow.id)
        }
        step="schedule"
        try {
            shelf.save(flow.copy(schedule=plan))
            FlowAlarms.sync(ctx,"default",flow.id,plan)
            val first=checkNotNull(job())
            check(first.isPersisted)
            step="job-delivery"
            ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(
                "cmd jobscheduler run -f "+ctx.packageName+" "+first.id
            )).use {it.readBytes()}
            val report=awaitReport(flow,true)
            step="rearm"
            val end=elapsed+12000
            while(elapsed<end && job()?.let {it.id!=first.id}!=true)SystemClock.sleep(150)
            check(job()?.let {it.id!=first.id}==true && FlowChatGate.host==null)
            log("activity=0 rearmed=1")
            return report
        }finally{
            FlowAlarms.sync(ctx,"default",flow.id,FlowSchedule())
            shelf.get(flow.id)?.let {shelf.save(it.copy(schedule=FlowSchedule()))}
        }
    }

    private fun runWorkflow(timed:Boolean){
        val id=checkNotNull(marker.getString("id",null))
        val flow=checkNotNull(shelf.get(id))
        validate(flow)
        val before=shelf.text(id)
        val began=elapsed
        val wall=System.currentTimeMillis()
        val report=if(timed)runScheduled(flow) else{
            step="open-workflow"
            check(shelf.store.getString("selected",null)==id)
            workflowPage()
            step="manual-run"
            press(hasText("运行") and isEnabled())
            awaitReport(flow,false)
        }
        val transcript=shelf.text(id)
        val lines=chatLines(transcript).filter {it.offset>=before.length}
        val questions=lines.filter {it.text.startsWith("你 · ")}
        val turns=questions.mapNotNull {prefs.getString("turn.$id."+it.offset,null)}
        val data=prefs.all
        val calls=data.filterKeys {it.startsWith("call.")}.values.map {JSONObject(it.toString())}
            .filter {it.optString("turn") in turns}
        val lists=calls.filter {it.optString("name")=="list_files" && it.optString("state")=="ok"}
        val auto=ReviewEntry.entries(prefs.getString(ReviewEntry.key,"").orEmpty())
            .count {it.timestamp>=wall && it.id=="list_files" && it.outcome==ReviewOutcome.Auto}
        val usage=turns.count {prefs.contains("tokens.$it")}
        val codex=turns.count {prefs.contains("codex.turn.$it")}
        val status=report.state
        log("state=$status sent="+report.sent+" turns="+turns.size+" calls="+calls.size+
            " list_ok="+lists.size+" auto=$auto usage=$usage codex=$codex run_ms="+(elapsed-began))
        step="route"
        check(status=="success" && report.sent==6 && report.timed==timed)
        val route=flow.spec.steps[1]
        val outer=route.yes.single()
        val inner=outer.yes.single()
        val expected=setOf(flow.spec.steps.first().id,route.id,outer.id,inner.id,inner.yes.single().id)
        check(report.cards.keys==expected && report.cards.values.all {it.first=="success"})
        step="messages"
        check(transcript.startsWith(before) && questions.size==6 && turns.distinct().size==6)
        val firstAnswer=lines.takeWhile {it.offset<questions[1].offset}.last {it.text.startsWith("助手 · ")}
        check("README.md" in firstAnswer.text && "{{last}}" !in questions[1].text)
        check(questions.drop(2).map {it.text.substringAfter("CHECK-").take(3)}==listOf("3-1","4-2","5-1","6-2"))
        step="tool-receipt"
        check(lists.any {it.optString("turn")==turns.first() && "README.md" in it.optString("detail")})
        check(auto>0)
        step="usage"
        check(usage>0)
        if(engine==ModelEngine.Codex)check(codex==6)
        if(!timed){
            step="open-thread"
            press(hasText("执行完成"))
            ui.waitUntil(15000){ui.onAllNodesWithContentDescription("消息").fetchSemanticsNodes().isNotEmpty()}
            check(prefs.getString("chatThread",null)==id)
        }
    }

    @Test fun liveWorkflow(){
        assumeTrue(Build.HARDWARE=="ranchu" && opts.getString("flowLive")=="yes")
        check(stage in setOf("setup","generate","manual","timed"))
        try {
            check(ctx.getSharedPreferences("projects",0).getString("active","default")=="default")
            if(stage!="setup"){
                check(marker.getString("engine",null)==engine.name)
                check(prefs.getString("modelEngine",null)==engine.name && prefs.getBoolean("execution.auto",false))
            }
            when(stage){
                "setup" -> setup()
                "timed" -> runWorkflow(true)
                else -> ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                    if(stage=="generate")generate() else runWorkflow(false)
                }
            }
            log("verified=1")
        }catch(failure:Throwable){
            // Compose assertion exceptions can include screenshots' text or the UI tree.
            // Do not propagate those, HTTP diagnostics, or model output to the test runner.
            log("failed=$step type="+failure.javaClass.simpleName)
            throw AssertionError("Live workflow failed at $step")
        }
    }
}
