package com.alky.aide

import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Only run against a clean, disposable AVD. Never replace an existing project. */
class HelloWorldUiTest {
    @get:Rule val ui=createEmptyComposeRule()

    @Test fun firstRunReadWriteVerifyAndRepeat(){
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("helloProbe")=="yes")
        val prefs=context.getSharedPreferences("studio",0)
        check(!WorkspaceStorage.prefs(context).contains("opened.default") && !prefs.contains("chat"))
        check(context.getSharedPreferences("projects",0).getString("active","default")=="default")
        fun waitText(text:String){
            ui.waitUntil(15000){ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()}
            ui.waitForIdle()
        }
        fun sendAndConfirm(file:String){
            ui.onNodeWithContentDescription("发送").performTouchInput {click()}
            ui.waitUntil(15000){
                if(prefs.getString("chat","").orEmpty().contains("已保存并回读核对") &&
                    prefs.getString("chat","").orEmpty().contains(file))true
                else {
                    val button=ui.onAllNodesWithText("仅允许这次")
                    if(button.fetchSemanticsNodes().isNotEmpty())button[0].performClick()
                    false
                }
            }
            ui.waitForIdle()
        }
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            waitText("稍后设置")
            ui.onNodeWithText("稍后设置").performClick()
            waitText(helloPrompt)
            val workspace=Workspace(context)
            assertEquals(listOf("README.md","tasks.md"),workspace.names())
            assertEquals(unboundScheme,prefs.getString("scheme.selection",null))
            assertEquals("Hello World",context.getSharedPreferences("projects",0).getString("label.default",null))
            ui.onNodeWithText(helloPrompt).performTouchInput {click()}
            ui.waitForIdle()
            sendAndConfirm("report.md")
            val original=workspace.readSource("report.md")
            assertEquals(taskReport(helloTasks),original)
            assertTrue(original.contains("2 / 4"))
            val edited=helloTasks.replace("[ ] 整理路线","[x] 整理路线")
            workspace.write("tasks.md",edited)
            ui.onNodeWithContentDescription("消息").performTextInput("/hello")
            ui.waitForIdle()
            sendAndConfirm("report-2.md")
            assertEquals(original,workspace.readSource("report.md"))
            assertEquals(taskReport(edited),workspace.readSource("report-2.md"))
            assertEquals(edited,Workspace(context).readSource("tasks.md"))
            val names=prefs.all.filterKeys {it.startsWith("call.")}.values.map {JSONObject(it.toString()).getString("name")}
            assertEquals(mapOf("list_files" to 2,"read_file" to 4,"write_file" to 2),names.groupingBy {it}.eachCount())
            assertFalse(workspace.hasPreviousBuild)

            // The retained native shortcut goes through the normal review
            // gate. While it is waiting, its card must already be on screen.
            ui.onNodeWithContentDescription("添加上下文与操作").performClick()
            waitText("工具")
            ui.onNodeWithText("工具").performClick()
            waitText("Kotlin 构建并运行")
            ui.onNodeWithText("Kotlin 构建并运行").performScrollTo().performClick()
            ui.waitForIdle()
            ui.onNodeWithContentDescription("消息").assertTextContains("/kotlin-run")
            ui.onNodeWithContentDescription("发送").performTouchInput {click()}
            waitText("仅允许这次")
            ui.onNodeWithText("待审批").assertIsDisplayed()
            val pending=prefs.all.filterKeys {it.startsWith("call.")}.values.map {JSONObject(it.toString())}
                .single {it.getString("name")=="create_run_kotlin"}
            assertEquals("running",pending.getString("state"))
            ui.onNodeWithText("拒绝").performClick()
            waitText("已停止")
            assertFalse(workspace.file(kotlinEntry).exists())
            assertFalse(workspace.hasPreviousBuild)
        }
    }
}
