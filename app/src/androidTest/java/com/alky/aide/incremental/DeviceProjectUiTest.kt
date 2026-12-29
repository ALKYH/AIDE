package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import android.os.Environment
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Fresh, disposable QA emulator only. Launches the actual activity, no content overrides. */
class DeviceProjectUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private val context=run.targetContext
    private val args=InstrumentationRegistry.getArguments()

    private fun waitFor(matcher:SemanticsMatcher):SemanticsNodeInteraction {
        ui.waitUntil(15000){ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return ui.onAllNodes(matcher).onFirst()
    }
    private fun tap(name:String){
        waitFor(hasContentDescription(name) or hasText(name)).performClick()
        ui.waitForIdle()
    }
    private val projectMode=hasContentDescription("切换到项目模式")
    private val globalMode=hasContentDescription("切换到全局模式")
    private fun awaitMode(global:Boolean){
        val active=if(global)globalMode else projectMode
        val other=if(global)projectMode else globalMode
        waitFor(active and isSelected() and isEnabled()).assertIsDisplayed()
        ui.onNode(other).assertIsDisplayed().assertIsNotSelected()
        ui.onNodeWithContentDescription("工具详情与终端").assertDoesNotExist()
    }
    private fun chooseMode(global:Boolean){
        waitFor((if(global)globalMode else projectMode) and isEnabled()).performTouchInput {click()}
        awaitMode(global)
    }
    private fun capture(name:String){
        if(args.getString("deviceCapture")!="yes")return
        ui.waitForIdle()
        // The graphics driver can still be presenting the last scene when
        // Compose's virtual test clock finishes the handoff.
        ui.mainClock.advanceTimeBy(120)
        ui.waitForIdle()
        android.os.SystemClock.sleep(500)
        val screen=run.uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null),"project-$name.png").outputStream().use {
            screen.compress(Bitmap.CompressFormat.PNG,100,it)
        }
        screen.recycle()
    }

    @Test fun switchStartTaskVerifyDiffUndoAndReturnToProject()=withDeviceDownloadsProbe("deviceProbe"){directory,dir->
        val library=context.getSharedPreferences("projects",0)
        check(!library.contains("last.device") && library.getString("active","default")=="default")
        context.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        val folder=Workspace(context)
        check(folder.isHello && folder.preferences.getString("chat","").isNullOrEmpty())
        val original=folder.readSource("tasks.md")
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            try {
                awaitMode(false)
                tap("工作区")
                waitFor(hasContentDescription("源码编辑器"))
                tap("切换项目")
                waitFor(hasText("全部项目"))
                ui.onNodeWithText("文件夹").assertDoesNotExist()
                ui.onNodeWithText("全局增量").assertDoesNotExist()
                tap("切换项目")
                awaitMode(false)
                capture("switch")
                // Start on the selected thumb and travel to the adjacent segment.
                ui.onNode(projectMode).performTouchInput {
                    swipe(center,center.copy(x=center.x+width),durationMillis=320)
                }
                awaitMode(true)
                waitFor(hasContentDescription("工作区目录"))
                waitFor(hasText("内部存储"))
                ui.onNodeWithContentDescription("切换项目").assertDoesNotExist()
                ui.onNodeWithText("项目文件夹").assertDoesNotExist()
                ui.onNodeWithText("AIDE · 当前项目").assertDoesNotExist()
                val active=checkNotNull(library.getString("active",null))
                val w=Workspace(context,active)
                val log=DeviceJournal(DeviceFiles(w))
                assertTrue(w.isDeviceProject)
                assertTrue(log.recent().isEmpty())
                capture("roots")
                tap("内部存储")
                tap(Environment.DIRECTORY_DOWNLOADS)
                tap(dir.name)
                waitFor(hasText("目录为空"))
                tap("对话")
                waitFor(hasContentDescription("消息")).assertIsDisplayed()
                ui.onNodeWithContentDescription("选择工作目录").assertDoesNotExist()
                ui.onNodeWithText("项目文件夹").assertDoesNotExist()
                waitFor(hasContentDescription("添加上下文与操作")).assertIsDisplayed()
                capture("chat")
                tap("工作区")
                waitFor(hasText("目录为空"))
                tap("工作区助手")
                waitFor(hasContentDescription("询问当前工作区")).performTextInput("写入 计划.md：从对话创建的文本")
                ui.waitForIdle()
                waitFor(hasContentDescription("发送工作区消息")).performTouchInput {click()}
                waitFor(hasText("仅允许这次"))
                tap("仅允许这次")
                tap("查看完整对话")
                waitFor(hasText("已修改 1 个文件"))
                val added=log.recent().single()
                assertEquals("$directory/计划.md",added.path)
                assertEquals("write_file",added.author.tool)
                assertTrue(added.author.turn.isNotBlank() && added.author.call.isNotBlank())
                assertEquals("从对话创建的文本",log.text(added.path))
                tap("已修改 1 个文件")
                tap(added.path)
                waitFor(hasText("本轮修改前 → 修改后"))
                waitFor(hasText("从对话创建的文本")).assertIsDisplayed()
                capture("diff")
                tap("关闭差异")
                tap("撤销本轮")
                waitFor(hasText("本轮已撤销"))
                assertNull(log.files.read(added.path))
                assertTrue(log.net().isEmpty())
                tap("工作区")
                tap("工作区目录")
                waitFor(hasText("变更"))
                tap("变更")
                tap("展开 Git 页面")
                waitFor(hasText("时间线"))
                tap("时间线")
                waitFor(hasText("计划.md"))
                capture("history")
                val doc="$directory/手动修改.txt"
                log.files.replace(doc,null,"原件".toByteArray())
                tap("工作区目录")
                tap("文件")
                tap("展开文件页面")
                waitFor(hasText("手动修改.txt")).performClick()
                val editor=waitFor(hasContentDescription("源码编辑器"))
                editor.performTextReplacement("编辑器草稿")
                ui.waitForIdle()
                log.files.replace(doc,"原件".toByteArray(),"另一个程序已更新".toByteArray())
                tap("保存文件")
                waitFor(hasText("没有覆盖原文件"))
                assertEquals("另一个程序已更新",log.text(doc))
                assertFalse(log.recent().any {it.path==doc})
                capture("conflict")
                tap("保留草稿")
                waitFor(hasContentDescription("源码编辑器")).assertTextContains("编辑器草稿")
                tap("保存文件")
                tap("放弃并重载")
                waitFor(hasText("另一个程序已更新"))
                waitFor(hasContentDescription("源码编辑器")).performTextReplacement("已核对，手动合并")
                tap("保存文件")
                ui.waitUntil(5000){log.recent().any {it.path==doc}}
                assertEquals("已核对，手动合并",log.text(doc))
                assertTrue(log.net().single().author.turn.isBlank())
                ui.waitForIdle()
                waitFor(hasContentDescription("源码编辑器")).performTextReplacement("切换时保留的草稿")
                ui.waitForIdle()
                chooseMode(false)
                waitFor(hasContentDescription("源码编辑器"))
                assertEquals("default",library.getString("active",null))
                assertEquals(original,folder.readSource("tasks.md"))
                assertEquals("已核对，手动合并",log.text(doc))
                assertEquals("切换时保留的草稿",DeviceDraftStore(w).load()?.text)
                assertTrue(folder.preferences.getString("chat","").isNullOrEmpty())
                chooseMode(true)
                waitFor(hasContentDescription("工作区目录"))
                assertEquals(active,library.getString("active",null))
                assertTrue(log.recent().any {it.inverse==added.id})
                waitFor(hasContentDescription("源码编辑器")).assertTextContains("切换时保留的草稿")
                tap("保存文件")
                ui.waitUntil(5000){DeviceDraftStore(w).load()==null}
                assertEquals("切换时保留的草稿",log.text(doc))

                // The same switch is reachable on every ordinary top-level page.
                tap("对话")
                waitFor(hasContentDescription("消息")).performTextInput("全局草稿")
                ui.onNodeWithContentDescription("选择工作目录").assertDoesNotExist()
                chooseMode(false)
                waitFor(hasContentDescription("消息")).assertIsDisplayed()
                ui.onNodeWithText("全局草稿").assertDoesNotExist()
                chooseMode(true)
                waitFor(hasContentDescription("消息")).assertTextContains("全局草稿").performTextClearance()
                chooseMode(false)
                waitFor(hasContentDescription("消息")).assertIsDisplayed()
                tap("设置")
                waitFor(hasText("个性化"))
                chooseMode(true)
                waitFor(hasText("个性化")).assertIsDisplayed()
                chooseMode(false)
                waitFor(hasText("个性化")).assertIsDisplayed()
                tap("工作流")
                waitFor(hasText("流程编排"))
                chooseMode(true)
                waitFor(hasText("流程编排")).assertIsDisplayed()
                ui.onNodeWithContentDescription("切换工作流、构建与预览").assertDoesNotExist()
                chooseMode(false)
                waitFor(hasText("流程编排")).assertIsDisplayed()
                ui.onNodeWithContentDescription("切换工作流、构建与预览").assertDoesNotExist()
                assertEquals("default",library.getString("active",null))
                assertEquals(original,folder.readSource("tasks.md"))
            }catch(failure:Throwable){
                capture("error")
                throw failure
            }
        }
    }
}
