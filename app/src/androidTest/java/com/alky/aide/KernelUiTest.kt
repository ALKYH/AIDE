package com.alky.aide

import com.alky.aide.engine.TaskStage

import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class KernelUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private fun locate(matcher:SemanticsMatcher):SemanticsNodeInteraction {
        val rows=ui.onAllNodes(matcher)
        try{ui.waitUntil(16000){rows.fetchSemanticsNodes().isNotEmpty()}}
        catch(failure:ComposeTimeoutException){
            throw AssertionError("Missing $matcher in settings\n"+ui.onRoot().printToString(maxDepth=12),failure)
        }
        ui.waitForIdle()
        return rows.onFirst()
    }
    private fun tap(text:String){locate(hasText(text) and hasClickAction()).performScrollTo().performClick(); ui.waitForIdle()}
    private fun back(){locate(hasContentDescription("返回")).performClick();ui.waitForIdle()}

    @Test fun toolCatalogAndTaskUndoAreReachableByTouch() {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(Build.HARDWARE=="ranchu" && args.getString("ledgerProbe")=="yes")
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val prefs=app.getSharedPreferences("studio",0)
        check(!prefs.contains("url") && !prefs.contains("chat"))
        app.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        ActivityScenario.launch<Studio>(Intent(app,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            locate(hasContentDescription("设置") or hasText("设置")).performClick()
            tap(extensionToolsPage)
            tap(toolCatalogPage)
            locate(hasText("搜索名称或工具 ID",substring=true))
            val initial=prefs.getString("agentDeniedTools","")
            locate(hasText("filesystem · ",substring=true) and hasClickAction()).performScrollTo().performClick()
            val toggle=locate(hasText(uiString(R.string.pref_family_fallback)) and hasClickAction())
            toggle.performScrollTo().performClick()
            ui.waitUntil(3000){prefs.legacyFamilies()=="filesystem"}
            toggle.performClick()
            ui.waitUntil(3000){prefs.legacyFamilies().isEmpty()}
            assertEquals(initial,prefs.getString("agentDeniedTools",""))
            back()
            back()
            val ws=Workspace(app)
            kotlinx.coroutines.runBlocking {
                val owner=scriptOwner(ws,"first")
                executeScript(ws,owner,"system","回归脚本"){
                    val author=DeviceAuthor("first",owner.turnId,owner.taskId,"file")
                    val snapshots=TurnSnapshots(ws.projectDir.resolve("chat-snapshots.git"),ws::file)
                    val files=WorkspaceFiles(ws,author=author,snapshots=snapshots)
                    files.commitText("receipt.tmp",null,"report")
                }
                check(TaskLedger.history(app,ws.projectId).first().stage==TaskStage.Completed)
                check(TaskLedger.history(app,ws.projectId,"RECEIPT").single().name=="回归脚本")
                check(TaskLedger.history(app,ws.projectId,"no-match").isEmpty())
            }
            tap(taskHistoryPage)
            tap("回归脚本")
            locate(hasText("receipt.tmp"))
            tap("撤销文件变更")
            locate(hasText("撤销")).performClick()
            ui.waitUntil(12000){!ws.file("receipt.tmp").exists()}
        }
    }
}
