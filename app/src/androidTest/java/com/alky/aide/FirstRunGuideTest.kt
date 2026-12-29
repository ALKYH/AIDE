package com.alky.aide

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

/** Requires a clean, disposable emulator. No external request, model key or system grant. */
class FirstRunGuideTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = ctx.getSharedPreferences("studio",0)
    private val guide = ctx.getSharedPreferences("first-run",0)
    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val found=ui.onAllNodes(matcher)
        ui.waitUntil(20000) { found.fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        return found.onFirst()
    }
    private fun text(label:String)=node(hasText(label))
    private fun press(label:String)=text(label).performClick()
    private fun action(label:String)=node(hasContentDescription(label)).performClick()
    private fun enter() = ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    @Test fun configureResumeFinishAndReopen() {
        assumeTrue(Build.HARDWARE=="ranchu" &&
            InstrumentationRegistry.getArguments().getString("guideProbe")=="yes")
        check(!guide.contains("complete") && !prefs.contains("url") && !prefs.contains("chat"))
        enter().use {
            text("你的随身工作区").assertIsDisplayed()
            press("深色")
            action("海蓝强调色")
            node(hasText("交互触感") and isToggleable()).assertIsOn().performClick()
            assertEquals("深色",prefs.getString("theme",null))
            assertEquals("海蓝",prefs.getString("palette",null))
            assertEquals("关",prefs.getString("interactionHaptics",null))
            press("下一步")
            text("选择你的助手").assertIsDisplayed()
            assertEquals(GuideStep.Model,GuideStep.resume(guide))
        }
        enter().use { activity ->
            text("选择你的助手").assertIsDisplayed()
            press(ModelEngine.Native.title)
            val fields=ui.onAllNodes(hasSetTextAction())
            ui.waitUntil(15000){fields.fetchSemanticsNodes().size>=3}
            fields[0].performTextReplacement("https://example.invalid/v1")
            fields[2].performTextReplacement("guide-test")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            text("保存并使用").performScrollTo().performClick()
            text("选择你的助手").assertIsDisplayed()
            ui.waitUntil(8000){prefs.getString("chatModel","")=="guide-test"}
            assertEquals("https://example.invalid/v1/chat/completions",prefs.getString("url",null))
            press(offlineModel)
            press("下一步")
            val library=KnowledgeStore.shared(ctx)
            node(hasText("持久记忆") and isToggleable()).assertIsOff().performClick()
            ui.waitUntil(8000){library.snapshot().memoryEnabled}
            node(hasText("自动整理记忆") and isToggleable()).assertIsOn().performClick()
            ui.waitUntil(8000){!library.snapshot().autoMemory}
            node(hasText("自定义技能") and isToggleable()).assertIsOn().performClick()
            ui.waitUntil(8000){!library.snapshot().skillsEnabled}
            assertTrue(library.snapshot().memoryEnabled)
            press("下一步")
            text("划定操作范围").assertIsDisplayed()
            press("编辑器")
            text("行内补全").assertExists()
            action("返回")
            press("新项目位置")
            press("私有存储")
            ui.waitUntil(8000){WorkspaceStorage.default(ctx)==WorkspaceStorage.internal}
            press("下一步")
            text("准备常用工具").assertIsDisplayed()
            text("Python 扩展").performScrollTo().performClick()
            text("运行组件").assertExists()
            action("返回")
            text("准备常用工具").assertIsDisplayed()
            node(hasText("跨次保留虚拟文件") and isToggleable()).assertIsOn().performClick()
            press("上一步")
            text("划定操作范围").assertIsDisplayed()
            press("下一步")
            press("开始使用")
            text(helloPrompt).assertExists()
            assertEquals("关",prefs.getString("pythonPersist",null))
            assertTrue(guide.getBoolean("complete",false))
            assertFalse(guide.contains("guideStep"))
            assertEquals(unboundScheme,prefs.getString("scheme.selection",null))
            assertFalse(ctx.packageManager.canRequestPackageInstalls())
            activity.recreate()
            text(helloPrompt).assertExists()
            node(hasContentDescription("设置") or hasText("设置")).performClick()
            text("开发环境").performScrollTo().performClick()
            press("设置引导")
            text("你的随身工作区").assertIsDisplayed()
            node(hasText("交互触感") and isToggleable()).assertIsOff()
            press("退出引导")
            text("设置引导").assertExists()
            assertTrue(guide.getBoolean("complete",false))
        }
    }
}
