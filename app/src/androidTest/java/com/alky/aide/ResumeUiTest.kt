package com.alky.aide

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.alky.aide.engine.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** User must explicitly restore the task and then submit a fresh message. */
class ResumeUiTest {
    @get:Rule val ui=createEmptyComposeRule()

    private fun locate(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val results=ui.onAllNodes(matcher)
        ui.waitUntil(20000){results.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return results.onFirst()
    }

    @Test fun restoreDoesNotAutomaticallyExecuteOrAttachFiles() {
        assumeTrue(disposableAgentDevice() && InstrumentationRegistry.getArguments().getString("durable")=="yes")
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val ctx=Workspace(app)
        val shelf=FlowShelf(app,ctx.projectId)
        val prefs=shelf.chat
        val thread=UUID.randomUUID().toString()
        val id=UUID.randomUUID().toString()
        val prompt="请从输入文件中整理清单"
        val receipt=AttachmentReceipt(listOf(SentFile("example.csv","text/csv",128)),false)
        val row="你 · "+prompt+receipt.suffix
        check(!prefs.contains("url") && !prefs.contains("chat"))
        app.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        shelf.append(thread,row,id)
        receipt.save(prefs,thread,0)
        val task=ExecutionContext(ctx.projectId,thread,id,id)
        runBlocking {
            val job=Job()
            TaskLedger.begin(app,task,TaskKind.Conversation,"Native",job)
            val journal=TurnJournal(app,task,TurnCheckpoint(workspaceStamp(shelf),0,id,0,chatDigest(row),true))
            journal.start()
            journal.request()
            journal.begin(ResolvedCall("run_python",JSONObject().put("code","print(1)"),"call","python","execute",2))
            TaskLedger.move(id,TaskStage.Interrupted)
            job.cancelAndJoin()
            check(TaskLedger.history(app,ctx.projectId).single().stage==TaskStage.Interrupted)
        }
        fun tap(text:String)=locate(hasText(text) and hasClickAction()).performScrollTo().performClick()
        ActivityScenario.launch<Studio>(Intent(app,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            locate((hasContentDescription("设置") or hasText("设置")) and hasClickAction()).performClick()
            tap(taskHistoryPage)
            tap(uiString(R.string.pref_chat)+"Native")
            tap(uiString(R.string.resume_action))
            locate(hasText(uiString(R.string.resume_files),substring=true))
            locate(hasText("run_python",substring=true))
            locate(hasText(uiString(R.string.resume_prepare)) and hasClickAction()).performClick()
            val message=locate(hasContentDescription(uiString(R.string.chat_message)))
            ui.waitUntil(10000){prefs.getString("chatThread",null)==thread}
            message.assertTextContains(prompt,substring=true)
            message.assertTextContains(uiString(R.string.resume_draft),substring=true)
            it.recreate()
            locate(hasContentDescription(uiString(R.string.chat_message))).assertTextContains(prompt,substring=true)
            assertEquals(encodeChatLine(row),shelf.text(thread))
            assertEquals(1,runBlocking {TaskLedger.history(app,ctx.projectId)}.size)
        }
    }
}
