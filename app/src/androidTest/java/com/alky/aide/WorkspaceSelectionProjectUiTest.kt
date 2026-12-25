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

/** A separate opt-in launch, with the stock Hello World project on a clean AVD. */
class WorkspaceSelectionProjectUiTest {
    @get:Rule val ui=createEmptyComposeRule()

    private fun node(matcher:SemanticsMatcher):SemanticsNodeInteraction {
        val matches=ui.onAllNodes(matcher)
        ui.waitUntil(10000){matches.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return matches.onFirst()
    }

    @Test fun crossDirectorySelectionIsAtomicAndDraftSurvivesCancel(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("projectPicker")=="yes")
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(!WorkspaceStorage.prefs(ctx).contains("opened.default"))
        val ws=Workspace(ctx)
        check(ws.isHello && ws.names()==listOf("README.md","tasks.md"))
        ws.write("docs/notes.md","第二份材料")
        ws.file("docs/binary.bin").writeBytes(byteArrayOf(0,1,2))
        ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            val draft="汇总这两份文档"
            node(hasContentDescription("消息")).performTextInput(draft)
            fun pick(){
                node(hasContentDescription("添加上下文与操作")).performClick()
                node(hasText("从工作区选择")).performClick()
                node(hasContentDescription("取消选择"))
            }
            fun row(name:String)=node(hasText(name) and isToggleable())
            pick()
            ui.onNodeWithContentDescription("新建条目").assertDoesNotExist()
            row("README.md").assertIsOff().performClick()
            node(hasText("docs") and hasClickAction()).performClick()
            row("notes.md").performClick()
            row("binary.bin").performClick()
            node(hasContentDescription("确认选择")).performClick()
            node(hasText("二进制文件",substring=true)).assertIsDisplayed()
            row("binary.bin").assertIsOn().performClick()
            node(hasText("已选 2 个文件")).assertIsDisplayed()
            node(hasContentDescription("上一级目录")).performClick()
            row("README.md").assertIsOn()
            node(hasContentDescription("确认选择")).performClick()
            node(hasContentDescription("消息")).assertTextContains(draft)
            val list=hasContentDescription("已添加的附件")
            node(list).performScrollToIndex(0)
            node(hasContentDescription("移除附件 README.md")).assertIsDisplayed()
            node(list).performScrollToIndex(1)
            node(hasContentDescription("移除附件 docs/notes.md")).assertIsDisplayed()
            pick()
            row("README.md").assertIsOn().performClick()
            node(hasContentDescription("取消选择")).performClick()
            node(list).performScrollToIndex(0)
            node(hasContentDescription("移除附件 README.md")).assertIsDisplayed()
            node(hasContentDescription("消息")).assertTextContains(draft)
        }
    }
}
