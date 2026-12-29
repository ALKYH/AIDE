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

/** Use only on a clean disposable emulator. Builds a local web app without installing it. */
class ChatOutputUiTest {
    @get:Rule val ui=createEmptyComposeRule()

    @Test fun previewBuildAndReturnToWorkflow(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("outputProbe")=="yes")
        val prefs=ctx.getSharedPreferences("studio",0)
        check(!WorkspaceStorage.prefs(ctx).contains("opened.default") && !prefs.contains("chat"))
        check(ctx.getSharedPreferences("projects",0).getString("active","default")=="default")
        ctx.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        prefs.edit().putString("projectType","web").putString("scheme.selection","android").commit()
        val ws=Workspace(ctx)
        check(ws.file("index.html").isFile && !ws.readyToInstall)
        fun send(command:String) {
            ui.waitUntil(15000){ui.onAllNodesWithContentDescription("消息").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription("消息").performTextInput(command)
            ui.onNodeWithContentDescription("发送").performTouchInput {click()}
        }
        fun waitForResult(complete:()->Boolean){
            ui.waitUntil(30000) {
                if(complete())true else {
                    val permission=ui.onAllNodesWithText("仅允许这次")
                    if(permission.fetchSemanticsNodes().isNotEmpty())permission[0].performClick()
                    false
                }
            }
            ui.waitForIdle()
        }
        ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            send("/preview index.html")
            waitForResult {ui.onAllNodesWithText("静态预览").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("无法预览").assertDoesNotExist()
            ui.onNodeWithText("关闭").performClick()
            ui.waitForIdle()
            send("/build")
            waitForResult {ws.readyToInstall}
            assertEquals(apkFileSha256(ws.artifact),previewFileDigest(ws.previewReceipt()))
            assertEquals(listOf(ws.artifact),ws.chatArtifacts())
            send("/artifacts")
            waitForResult {ui.onAllNodesWithText("签名已验证").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("导出 APK").assertExists()
            ui.onNodeWithText("安装 APK").assertExists()
            ui.onNodeWithText("关闭").performClick()
            ui.onNodeWithText("工作流").performClick()
            waitForResult {ui.onAllNodesWithContentDescription("管理工作流").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription("切换工作流、构建与预览").assertDoesNotExist()
        }
    }
}
