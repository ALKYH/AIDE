package com.alky.aide

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskStage
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Disposable AVD only. The host passes a one-use connection file over stdin. */
class LiveExecutionTest {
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

    private fun log(line:String)=File(ctx.cacheDir,"live-execution").appendText(line+"\n")
    private var grants=0
    private var lastId=""
    private fun ask(turn:Int,prompt:String):SentRequest {
        val start=SystemClock.elapsedRealtime()
        var firstAction=0L
        val previous=prefs.getString("chat","").orEmpty()
        val before=prefs.all.keys.toSet()
        node(hasContentDescription(uiString(R.string.chat_message))).performTextReplacement(prompt)
        node(hasContentDescription(uiString(R.string.chat_send)) and isEnabled()).performTouchInput {click()}
        val approvals=ui.onAllNodesWithText(uiString(R.string.chat_allow_once))
        val stop=ui.onAllNodesWithContentDescription(uiString(R.string.chat_stop))
        fun calls()=prefs.all.filterKeys { it.startsWith("call.") && it !in before }.values.map { JSONObject(it.toString()) }
        ui.waitUntil(185000) {
            if(firstAction==0L && calls().isNotEmpty())firstAction=SystemClock.elapsedRealtime()-start
            // Querying semantics can advance the UI clock. Re-read the ledger
            // afterwards so the grant never targets the previous call.
            if(approvals.fetchSemanticsNodes().isNotEmpty()){
                val running=calls().filter { it.optString("state")=="running" }
                if(running.isEmpty())return@waitUntil false
                if(turn!=1 || running.any { it.optString("name")!=pythonTool } || ++grants>6){
                    log("stage=unexpected-approval")
                    error("Approval outside the isolated Python task")
                }
                log("stage=python-approval")
                approvals.onFirst().performClick()
                SystemClock.sleep(350)
                return@waitUntil false
            }
            val rows=calls()
            chatLines(prefs.getString("chat","").orEmpty().removePrefix(previous).trim()).lastOrNull()?.text?.startsWith("助手 · ")==true &&
                rows.none {it.optString("state")=="running"} && stop.fetchSemanticsNodes().isEmpty()
        }
        ui.waitForIdle()
        val id=if(turn==1)pythonTool else "list_files"
        log("stage="+(if(turn==1)"written" else "read-only"))
        if (calls().none { it.optString("name")==id && it.optString("state")=="ok" }) {
            log("stage="+when {
                calls().isEmpty() -> "missing-call"
                calls().any { it.optString("name")==id } -> "tool-failed"
                else -> "unexpected-tool"
            })
            val latest=runBlocking { LastRequests.load(ctx,requestSlot("default",prefs.getString("chatThread","first")!!)) }
            if(latest==null || latest.id==lastId) log("stage=no-request")
            else {
                val sent=JSONObject(latest.bytes.decodeToString())
                val tools=sent.optJSONArray("tools")?.toString().orEmpty()
                log("stage="+if(prompt in sent.toString())"prompt-present" else "prompt-absent")
                log("stage="+if("End of prior conversation." in sent.toString())"history-replay" else "history-none")
                log("stage="+if("list_files" in tools || "\"filesystem\"" in tools)"catalog-list" else "catalog-no-list")
                log("stage="+if(pythonTool in tools || "\"python\"" in tools)"catalog-python" else "catalog-no-python")
                log("stage="+if(latest.usage!=null)"metered" else "no-usage")
            }
            val text=prefs.getString("chat","").orEmpty().substringAfterLast("助手 · ")
            log("stage="+when {
                text.isBlank()->"empty-reply"
                "probe-" in text->"marker-reply"
                "list_files" in text->"tool-text"
                "Codex" in text->"engine-notice"
                text.trim().toIntOrNull()!=null->"number-repeated"
                "totals.txt" in text->"filename-only"
                text.contains("permission",true)->"permission-notice"
                else -> "other-reply"
            })
            val completed=runBlocking {TaskLedger.history(ctx,"default")}.firstOrNull {it.kind==TaskKind.Conversation}
            log("stage="+if(completed?.stage==TaskStage.Completed)"done" else "incomplete")
            error("No successful tool result")
        }
        if(turn==2)check(calls().none{it.optString("name") in setOf(pythonTool,"write_file")})
        val slot=requestSlot("default",prefs.getString("chatThread","first")!!)
        val req=checkNotNull(runBlocking { LastRequests.load(ctx,slot) })
        val tools=JSONObject(req.bytes.decodeToString()).getJSONArray("tools")
        val usage=checkNotNull(req.usage)
        val parts=usage.parts
        val cached=if(usage.cacheReported && parts!=null)parts.prompt-parts.input else -1
        log("sample=$turn bytes="+tools.toString().toByteArray().size+" first=$firstAction prompt="+(parts?.prompt ?: -1)+" cached=$cached calls="+calls().size)
        lastId=req.id
        check(!checkNotNull(req.usage).estimated)
        check(prefs.all.keys.any {it.startsWith("tokens.") && it !in before})
        return req
    }

    @Test fun writeRevokeAndUndo(){
        assumeTrue(Build.HARDWARE=="ranchu" && args.getString("executionProbe")=="yes")
        val legacy=args.getString("toolVersion")=="1"
        val engine=ModelEngine.valueOf(args.getString("engine")!!)
        log("stage=setup")
        check(!prefs.contains("url") && !prefs.contains("chat"))
        val file=File(ctx.cacheDir,"live-model.json")
        val conf=try { JSONObject(file.readText()) } finally { file.delete() }
        val url=conf.getString("url")
        val model=conf.getString("model")
        check(url.startsWith("https://") && CPython.installed(ctx))
        ModelSession().update(ctx,url,conf.getString("key"),true)
        prefs.edit().putString(legacyFamiliesKey,if(legacy)"*" else "").putString("url",url).putString("model",model).putString("chatModel",model)
            .putString("modelEngine",engine.name).putString("toolGroups","文件读取,文件修改,$pythonGroup")
            .putString("agentDeniedTools","replace_at,search_source,read_lines")
            .putString("chatSuggestions","关").putString("taskAlerts","关").commit()
        ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        if (engine==ModelEngine.Codex) runBlocking { prepareLiveCodex(ctx) }

        val lang=args.getString("language").orEmpty().substringBefore('-')
        check(uiString(R.string.chat_send)==if(lang=="en")"Send" else "发送")
        val ws=Workspace(ctx)
        val target="totals.txt"
        val n=(19..4567).random()
        ws.write("data/alpha.txt",n.toString())
        ws.write("data/beta.txt","17")
        check(!ws.file(target).exists())
        val start=SystemClock.elapsedRealtime()
        ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario->
            log("stage=writing")
            val first=ask(1,"Use the isolated Python execution tool once in the current project. Use pathlib.Path('data').glob('*.txt') to find all input integers, sum them and write only the decimal result to totals.txt in the current directory. Read back that file in the same script and reply with the result. No other tools.")
            check(first.engine==engine && ws.readSource(target).trim()==(n+17).toString())
            val record=runBlocking {TaskLedger.history(ctx,"default",target)}.single {it.kind==TaskKind.Tool && it.bytes>0 && it.stage==TaskStage.Completed}
            check(record.context.toolCallId.isNotBlank() && record.context.conversationId==prefs.getString("chatThread","first"))
            log("stage=revoking")
            prefs.edit().putString("toolGroups","文件读取").putString("agentDeniedTools",pythonTool+",write_file").commit()
            val marker="probe-"+(10000..99999).random()+".txt"
            ws.write(marker,"unrelated")
            scenario.recreate()
            val next=ask(2,"I added a file to the project root. List workspace files once to identify the new filename beginning with probe-. Reply with its complete filename, whether totals.txt exists, and the sum from your previous reply. No other tools.")
            val tools=JSONObject(next.bytes.decodeToString()).getJSONArray("tools")
            val ids=(0 until tools.length()).map { i ->
                val tool=tools.getJSONObject(i)
                (tool.optJSONObject("function") ?: tool).optString("name")
            }
            check(first.id!=next.id && (if(legacy)"list_files" else "filesystem") in ids)
            check(pythonTool !in ids && "python" !in ids && "write_file" !in ids && "\"write\"" !in tools.toString())
            check(marker in prefs.getString("chat","").orEmpty().substringAfterLast("助手 · "))
            check((n+17).toString() in prefs.getString("chat","").orEmpty().substringAfterLast("助手 · "))
            log("stage=undo")
            val count=runBlocking {TaskLedger.undo(ws,record)}
            check(count==1 && !ws.file(target).exists() && ws.readSource(marker)=="unrelated")
            check(ws.readSource("data/alpha.txt")==n.toString() && ws.readSource("data/beta.txt")=="17")
            val saved=prefs.all.keys.count {it.startsWith("codex.remote.")}
            if(engine==ModelEngine.Codex)check(saved>=2)
            log("ms="+(SystemClock.elapsedRealtime()-start)+" turns=2 writes=$count approvals=$grants codex=$saved")
            log("stage=verified")
        }
    }
}
