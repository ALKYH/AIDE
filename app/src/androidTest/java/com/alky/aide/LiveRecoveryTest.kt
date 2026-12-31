package com.alky.aide

import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskStage
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Opt-in disposable probe. The host force-stops only the QA package after
 * the first confirmed write, then launches the second test without a reset. */
class LiveRecoveryTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext
    private val args=InstrumentationRegistry.getArguments()
    private val prefs=ctx.getSharedPreferences("studio",0)
    private val marker=File(ctx.cacheDir,"recovery-stages")
    private val input="data/number.txt"
    private val first="subtotal.txt"
    private val last="total.txt"
    private fun log(stage:String)=marker.appendText("stage=$stage\n")
    private fun probe():ModelEngine {
        assumeTrue(disposableAgentDevice() && args.getString("recoveryProbe")=="yes" &&
            ctx.packageName.endsWith(".probe370"))
        return ModelEngine.valueOf(checkNotNull(args.getString("engine")))
    }
    private fun screen()=ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    private fun node(m:SemanticsMatcher):SemanticsNodeInteraction {
        val nodes=ui.onAllNodes(m)
        ui.waitUntil(20_000){nodes.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return nodes.onFirst()
    }
    private fun conversations()=runBlocking {TaskLedger.history(ctx,"default")}.filter {it.kind==TaskKind.Conversation}
    private fun runUntil(ws:Workspace,previous:String?){
        val before=prefs.all.keys.toSet()
        node(hasContentDescription(uiString(R.string.chat_send)) and isEnabled()).performTouchInput {click()}
        val approvals=ui.onAllNodesWithText(uiString(R.string.chat_allow_once))
        var allowed=0
        ui.waitUntil(180_000){
            val active=conversations().firstOrNull {it.context.taskId!=previous} ?: return@waitUntil false
            if(previous==null && ws.file(first).isFile){
                val saved=runBlocking {TaskLedger.bookmark(ctx,active.context.taskId)}
                if(saved!=null && saved.sent>=2 && saved.ok>0 && saved.pending.isBlank() && !active.stage.terminal){
                    check(ws.readSource(first).trim().toInt()==ws.readSource(input).trim().toInt()+17)
                    check(!ws.file(last).exists())
                    check(prefs.edit().commit())
                    File(ctx.cacheDir,"first-modified").writeText(ws.file(first).lastModified().toString())
                    log("ready")
                    // Give the external driver a chance to interrupt the model request.
                    ui.waitUntil(20_000){false}
                    error("Host did not stop the probe")
                }
            }
            if(approvals.fetchSemanticsNodes().isNotEmpty()){
                val calls=prefs.all.filterKeys {it.startsWith("call.") && it !in before}.values
                    .map {JSONObject(it.toString())}.filter {it.optString("state")=="running"}
                if(calls.isEmpty())return@waitUntil false
                check(calls.all {it.optString("name") in setOf(pythonTool,"read_file","write_file")} && ++allowed<=8)
                log("approval")
                approvals.onFirst().performClick()
                SystemClock.sleep(300)
                return@waitUntil false
            }
            if(active.stage.terminal){
                log(active.stage.name)
                val events=prefs.all.filterKeys {it.startsWith("call.") && it !in before}
                    .values.map {JSONObject(it.toString())}
                for(event in events){
                    val name=event.optString("name")
                    val state=event.optString("state")
                    val detail=event.optString("detail")
                    val category=when{
                        "未获" in detail || "拒绝" in detail->"denied"
                        "不存在" in detail || "FileNotFound" in detail->"missing"
                        "连接" in detail || "断开" in detail->"connection"
                        "权限" in detail || "未启用" in detail->"permission"
                        "Error" in detail->"script"
                        else->"none"
                    }
                    if(name in setOf(pythonTool,"list_files","read_file","write_file",planTool,codexPlanTool,askUserTool) &&
                        state in setOf("ok","running","failed","stopped"))log("call_"+name+"_"+state+"_"+category)
                }
                if(active.stage!=TaskStage.Completed){
                    val message=prefs.getString("chat","").orEmpty().substringAfterLast("助手 · ")
                    if(message.contains("未确认生成 "+first))log("missingFirst")
                    if(message.contains("未确认生成 "+last))log("missingLast")
                    if(ws.file(last).exists())log("outputExists")
                    if(message.contains("未完成"))log("verification")
                    val block=listOf("已提交","再次","缺少","待确认","未授权","重试","没有","无法","已暂停","拒绝","不存在","请确认","阻塞")
                    block.forEachIndexed {n,reason->if(reason in message)log("block$n")}
                    if(message.contains("没有新结果"))log("noProgress")
                }
                check(previous!=null && active.stage==TaskStage.Completed)
                return@waitUntil true
            }
            false
        }
    }
    @Test fun start(){
        val engine=probe()
        check(!prefs.contains("url") && !prefs.contains("chat") && CPython.installed(ctx))
        val file=File(ctx.cacheDir,"live-model.json")
        val conf=try {JSONObject(file.readText())} finally {file.delete()}
        val url=conf.getString("url")
        check(url.startsWith("https://"))
        val model=conf.getString("model")
        ModelSession().update(ctx,url,conf.getString("key"),true)
        prefs.edit().putString("url",url).putString("model",model).putString("chatModel",model)
            .putString("modelEngine",engine.name).putString("toolGroups","文件读取,文件修改,$pythonGroup")
            .putString("agentDeniedTools",listOf("replace_at","search_source","read_lines",registerPythonTool,callPythonTool).joinToString(","))
            .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
        ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        if(engine==ModelEngine.Codex)runBlocking {prepareLiveCodex(ctx)}
        val ws=Workspace(ctx)
        ws.write(input,(100..9000).random().toString())
        check(!ws.file(first).exists() && !ws.file(last).exists())
        log("started")
        screen().use {
            val prompt="只在当前项目工作。请分两次独立的隔离 Python 调用完成任务。第一步，把 data/number.txt 中的整数加 17，另存为 subtotal.txt。"+
                "确认第一步成功后，第二次调用再读取 subtotal.txt，将其值乘 3，另存为 total.txt。文件中只写数字。"+
                "如果部分工作已完成，请先核对现有文件，严禁覆盖已有结果，继续缺少的步骤。完成后回复最终数值。"
            node(hasContentDescription(uiString(R.string.chat_message))).performTextReplacement(prompt)
            runUntil(ws,null)
        }
    }

    @Test fun resume(){
        val engine=probe()
        val ws=Workspace(ctx)
        val owner=conversations().single()
        check(owner.stage==TaskStage.Interrupted && owner.name==engine.name && !ws.file(last).exists())
        val id=owner.context.taskId
        val anchor=runBlocking {TaskLedger.bookmark(ctx,id)}?.codex
        if(engine==ModelEngine.Codex){
            checkNotNull(anchor)
            log("anchor")
        }else check(anchor==null)
        val restrict=args.getString("changedScope")=="yes"
        if(restrict){
            check(anchor!=null)
            val previous=prefs.getString("agentDeniedTools","").orEmpty()
            check("list_files" !in previous)
            check(prefs.edit().putString("agentDeniedTools","$previous,list_files").commit())
            log("revoke")
        }
        val modified=File(ctx.cacheDir,"first-modified").readText().toLong()
        check(ws.file(first).lastModified()==modified)
        val expected=ws.readSource(input).trim().toInt()+17
        log("interrupted")
        fun tap(name:String)=node(hasText(name) and hasClickAction()).performScrollTo().performClick()
        screen().use {
            node((hasContentDescription("设置") or hasText("设置")) and hasClickAction()).performClick()
            tap(taskHistoryPage)
            tap(uiString(R.string.pref_chat)+engine.name)
            tap(uiString(R.string.resume_action))
            node(hasText(uiString(R.string.resume_prepare)) and hasClickAction()).performClick()
            node(hasContentDescription(uiString(R.string.chat_message))).assertTextContains(first,substring=true)
            check(conversations().size==1)
            log("draft")
            runUntil(ws,id)
            val resumed=conversations().single {it.context.taskId!=id}
            check(resumed.parent==id && resumed.context.conversationId==owner.context.conversationId)
            check(resumed.name==engine.name)
            if(anchor!=null){
                val task=resumed.context.turnId
                val remote=prefs.getString("codex.remote.$task",null)
                val next=prefs.getString("codex.turn.$task",null)
                check(!next.isNullOrBlank() && next!=anchor.turn && !remote.isNullOrBlank())
                if(restrict){
                    val newTools=checkNotNull(prefs.getStringSet("codex.tools.$task",null))
                    check(remote!=anchor.thread && "list_files" !in newTools && pythonTool in newTools)
                    log("scopeRebuilt")
                }else {
                    check(remote==anchor.thread)
                    log("nativeThreadResumed")
                }
            }
            check(ws.file(first).lastModified()==modified && ws.readSource(first).trim().toInt()==expected)
            check(ws.readSource(last).trim().toInt()==expected*3)
            runBlocking {
                check(TaskLedger.files(ctx,resumed.context.taskId).map {it.path}==listOf(last))
                check(TaskLedger.bookmark(ctx,id)==null && TaskLedger.bookmark(ctx,resumed.context.taskId)==null)
            }
            log("verified")
        }
    }
}
