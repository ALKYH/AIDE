package com.alky.aide

import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskStage
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ZenUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val app=InstrumentationRegistry.getInstrumentation().targetContext
    private fun waitFor(match:SemanticsMatcher):SemanticsNodeInteraction {
        val matches=ui.onAllNodes(match)
        ui.waitUntil(10_000){matches.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return matches.onFirst()
    }

    @Test fun readingCopyTimingAndWorkspaceSwitch(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("zenProbe")=="yes")
        val prefs=app.getSharedPreferences(projectPrefs("default"),0)
        check(!prefs.contains("url") && !prefs.contains("chat"))
        check(app.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit())
        val reply="**第一段**\n\n- 第二段"
        val turn=java.util.UUID.randomUUID().toString()
        val job=Job()
        TaskLedger.begin(app,conversationOwner("default","first",turn,null),TaskKind.Conversation,"Native",job)
        TaskLedger.move(turn,TaskStage.Completed)
        job.complete()
        check(prefs.edit().putString("chatModel",offlineModel).putString("chat","你 · 问题\n\n助手 · $reply")
            .putString("turn.first.0",turn).commit())
        ActivityScenario.launch<Studio>(Intent(app,Studio::class.java).setAction(Intent.ACTION_SEND)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            val global=hasContentDescription("切换到全局模式")
            val logo=hasContentDescription("AIDE") and hasClickAction()
            waitFor(logo).performClick()
            ui.waitForIdle()
            ui.onNode(global).assertDoesNotExist()
            ui.onNodeWithContentDescription("对话历史").assertDoesNotExist()
            waitFor(hasContentDescription("本轮更多操作")).performClick()
            waitFor(hasText("用时 ·",substring=true)).assertIsDisplayed()
            waitFor(hasText("复制回复")).performClick()
            ui.waitForIdle()
            val clipboard=app.getSystemService(android.content.ClipboardManager::class.java)
            assertEquals(reply,clipboard.primaryClip?.getItemAt(0)?.text.toString())
            Espresso.pressBack()
            waitFor(global).assertIsDisplayed()
            waitFor(logo).performClick()
            waitFor(logo).performClick()
            waitFor(global).performClick()
            waitFor(global and isSelected())
            waitFor(hasText("工作区") or hasContentDescription("工作区")).performClick()
            val monitor=hasContentDescription("变更监控")
            val files=hasContentDescription("工作区目录")
            waitFor(files and isSelected())
            waitFor(monitor).performClick()
            waitFor(monitor and isSelected()).performTouchInput {
                swipe(center,center.copy(x=center.x-width),300)
            }
            waitFor(files and isSelected())
            waitFor(hasText("内部存储")).assertIsDisplayed()
        }
    }
}
