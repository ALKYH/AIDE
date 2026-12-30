package com.alky.aide

import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** Opt in with -e approvalProbe yes on a clean disposable AVD. No remote model or credentials. */
class FlowApprovalTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun node(matcher:SemanticsMatcher):SemanticsNodeInteraction {
        val nodes = ui.onAllNodes(matcher)
        try {ui.waitUntil(20_000) { nodes.fetchSemanticsNodes().isNotEmpty() }}
        catch(failure:ComposeTimeoutException){throw AssertionError("Missing "+matcher.description,failure)}
        ui.waitForIdle()
        return nodes.onFirst()
    }

    private suspend fun pending(id:String):FlowRequest = withContext(Dispatchers.Main.immediate) {
        withTimeout(25_000) {
            while (FlowRuns.live?.pending == null) delay(50)
            val run = checkNotNull(FlowRuns.live)
            assertEquals(id, run.id)
            assertTrue(run.timed)
            assertFalse(run.interactive)
            checkNotNull(run.pending).also {
                assertEquals("write_file", it.name)
                assertFalse(it.result.isCompleted)
            }
        }
    }

    @Test fun cancelledApprovalCannotLeakAndNotificationOpensOnlyItsOwnThread() = runBlocking<Unit> {
        assumeTrue(Build.HARDWARE == "ranchu" &&
            InstrumentationRegistry.getArguments().getString("approvalProbe") == "yes")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val shelf = FlowShelf(app, "default")
        val prefs = shelf.chat
        check(!prefs.contains("url") && !prefs.contains("chat") && shelf.ids().isEmpty())
        check(!WorkspaceStorage.prefs(app).contains("opened.default"))
        check(app.getSharedPreferences("projects", 0).getString("active", "default") == "default")
        check(FlowChatGate.host == null && FlowRuns.live == null)
        app.getSharedPreferences("first-run", 0).edit().putBoolean("complete", true).commit()
        val ws = Workspace(app)
        val file = "approval-${UUID.randomUUID()}.txt"
        val marker = "flow-approved"
        val target = ws.file(file)
        check(!target.exists())
        val bound=InstrumentationRegistry.getArguments().getString("bound")=="yes"
        val id = shelf.create(FlowSpec("后台确认", listOf(FlowNode(prompt="写入 $file：$marker"))),
            if(bound)UUID.randomUUID().toString() else null)
        val thread=checkNotNull(shelf.get(id)).thread
        if(bound)shelf.append(thread,"你 · 之前的消息")
        val rule = FlowSchedule("interval", interval=60)
        try {
            val permission = FlowPermission(ws, thread)
            assertFalse(permission.hasRootSession)
            val audit = prefs.getString(ReviewEntry.key, null)
            assertTrue(permission.permitted("write_file", JSONObject().put("path", file)))
            assertFalse(permission.permitted("write_file", JSONObject().put("path", "../invalid.txt")))
            assertEquals(audit, prefs.getString(ReviewEntry.key, null))
            shelf.save(checkNotNull(shelf.get(id)).copy(schedule=rule))
            FlowAlarms.sync(app, "default", id, rule)
            assertEquals(1, FlowAlarms.status(app, "default").scheduled)
            fun start() = async(Dispatchers.Default) { runTimedFlow(app, "default", id, rule) }

            val cancelled = start()
            val stale = pending(id)
            assertFalse(target.exists())
            withContext(Dispatchers.Main.immediate) { checkNotNull(FlowRuns.live).stop() }
            withTimeout(10_000) { cancelled.await() }
            assertEquals("stopped", shelf.get(id)?.report?.state)
            assertFalse(target.exists())

            val accepted = start()
            val current = pending(id)
            assertNotSame(stale, current)
            assertFalse(stale.result.complete(true))
            assertFalse(current.result.isCompleted)
            assertEquals(file, current.args.getString("path"))
            assertFalse(target.exists())
            assertNotEquals(thread, prefs.getString("chatThread", "first"))
            val notification = TaskAlerts.destination(app, 0, "default" to thread)
            ActivityScenario.launch<Studio>(notification).use {
                val allow = node(hasText("仅允许这次"))
                assertEquals(thread, prefs.getString("chatThread", "first"))
                assertFalse(target.exists())
                allow.performClick()
                assertTrue(withTimeout(25_000) { accepted.await() })
                assertEquals("success", shelf.get(id)?.report?.state)
                assertEquals(marker, ws.readSource(file))
                assertTrue(shelf.text(thread).contains("已保存 $file"))
                if(bound){
                    assertTrue(shelf.text(thread).startsWith("你 · 之前的消息"))
                    assertEquals("",shelf.text(id))
                }
                assertTrue(ReviewEntry.entries(prefs.getString(ReviewEntry.key, "").orEmpty())
                    .any { it.id == "write_file" && it.outcome == ReviewOutcome.Approved })

                ui.waitForIdle()
                node((hasContentDescription("设置") or hasText("设置")) and hasClickAction()).performClick()
                node(hasText(backgroundPage)).performScrollTo().performClick()
                node(hasText("任务与确认通知")).assertExists()
                node(hasText("任务悬浮窗")).assertExists()
                assertFalse(prefs.getBoolean("taskOverlay", false))
                node(hasText("电池优化")).assertExists()
                node(hasText("当前项目已登记 1 项", substring=true)).assertExists()
                // Reveal the last row so the preceding link is above the floating dock.
                node(hasText("定时和事件触发由系统调度",substring=true)).performScrollTo()
                node(hasText("管理工作流")).performClick()
                node(hasContentDescription("AI 生成工作流")).assertExists()
            }
        } finally {
            FlowAlarms.sync(app, "default", id, FlowSchedule())
            shelf.delete(id)
            if (target.isFile && target.readText() == marker) target.delete()
        }
    }
}
