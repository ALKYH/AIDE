package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real panel, journal and filesystem in an isolated temporary project. */
class DevicePanelsUiTest {
    @get:Rule val ui=createEmptyComposeRule()

    private fun waitFor(matcher:SemanticsMatcher){
        ui.waitUntil(12000){ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
    }
    private fun tap(title:String){
        waitFor(hasText(title))
        ui.onNodeWithText(title).performClick()
        ui.waitForIdle()
    }
    private fun icon(label:String){
        waitFor(hasContentDescription(label))
        ui.onNodeWithContentDescription(label).performClick()
        ui.waitForIdle()
    }

    @Test fun assistantImpactFollowsLiveToolAndOnlyConfirmedEdits()=withDeviceDownloadsProbe("probeShared"){directory,dir->
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val prefs=ctx.getSharedPreferences(projectPrefs(id),0)
        check(prefs.edit().putString("projectType",deviceType).commit())
        val ws=Workspace(ctx,id)
        val journal=DeviceJournal(DeviceFiles(ws))
        val timeline=ChatTimeline(prefs)
        val turn="turn-two"
        var revision by mutableIntStateOf(0)
        try {
            journal.save("$directory/previous.txt",null,"prev".toByteArray(),
                DeviceAuthor(timeline.thread,"turn-one","old","write_file"))
            timeline.openTurn(0,turn)
            val text="你 · 检查文件"
            prefs.edit().putString("chat",text).commit()
            ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java)
                .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
                scenario.onActivity {activity->
                    activity.setContent {
                        AideTheme(prefs,false){
                            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=WorkbenchGutter)){
                                DevicePanel(journal,true,false,directory,"",revision,true,{},{},{},{},changePage=remember {mutableStateOf(DeviceChangePage.Monitor)},liveTurn=turn)
                            }
                        }
                    }
                }
                waitFor(hasText("本轮暂未写入文件"))
                ui.onNodeWithText("previous.txt").assertDoesNotExist()
                fun call(name:String):String {
                    val call=timeline.startCall(name,org.json.JSONObject().put("path","notes.txt"),turn)
                    prefs.edit().putString("chat",prefs.getString("chat","")+"\n\n工具 · @"+call).commit()
                    return call
                }
                val read=call("read_file")
                waitFor(hasText("1 执行中"))
                timeline.finishCall(read,"ok","private data")
                waitFor(hasText("已完成"))
                ui.onNodeWithText("本轮暂未写入文件").assertIsDisplayed()
                tap("本轮工具 · 1 次")
                ui.onNodeWithText("private data",substring=true).assertDoesNotExist()
                val write=call("write_file")
                waitFor(hasText("本轮工具 · 2 次"))
                ui.onNodeWithText("本轮暂未写入文件").assertIsDisplayed()
                val event=journal.save("$directory/notes.txt",null,"ok".toByteArray(),
                    DeviceAuthor(timeline.thread,turn,write,"write_file"))
                timeline.finishCall(write,"ok","ok")
                ui.runOnIdle {revision++}
                waitFor(hasText("1 个文件 · 1 次操作",substring=true))
                waitFor(hasContentDescription("条目操作 notes.txt"))
                assertEquals(event,journal.agentEvents(timeline.thread,turn).single().id)
                assertEquals("ok",File(dir,"notes.txt").readText())
                ui.onNodeWithText("previous.txt").assertDoesNotExist()
            }
        }finally{
            journal.clearHistory()
            ws.root.deleteRecursively()
            privateProjectDir(ctx,id).deleteRecursively()
            ctx.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(ctx).edit().remove("root.$id").remove("opened.$id").remove("mode.$id").commit()
        }
    }

    @Test fun browseRenameVerifyBlameAndUndo()=withDeviceDownloadsProbe("probeShared"){directory,dir->
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val prefs=ctx.getSharedPreferences(projectPrefs(id),0)
        check(prefs.edit().putString("projectType",deviceType).commit())
        val ws=Workspace(ctx,id)
        val journal=DeviceJournal(DeviceFiles(ws))
        val base="第一行\n原有内容\n"
        val source=base.replace("原有内容","助手修改")
        var history by mutableStateOf(false)
        var revision by mutableIntStateOf(0)
        var location by mutableStateOf(directory)
        var opened=""
        var selected=0L
        try {
            val notes=File(dir,"notes.txt").apply {writeText(base)}
            val original=journal.save("$directory/notes.txt",base.toByteArray(),source.toByteArray(),
                DeviceAuthor("first","turn-one","call-1","write_file"))
            ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java)
                .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
                scenario.onActivity {activity->
                    activity.setContent {
                        AideTheme(prefs,false){
                            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=WorkbenchGutter)){
                                DevicePanel(journal,history,false,location,"",revision,false,
                                    {location=it},{opened=it},{selected=it.id},{revision++})
                            }
                        }
                    }
                }
                waitFor(hasText("1 项"))
                ui.onNodeWithText("项目文件夹").assertDoesNotExist()
                icon("新建或添加位置")
                tap("新建文件")
                waitFor(hasSetTextAction())
                ui.onNode(hasSetTextAction()).performTextReplacement("draft.txt")
                tap("确定")
                ui.waitUntil(12000){opened=="$directory/draft.txt"}
                icon("条目操作 draft.txt")
                tap("重命名")
                waitFor(hasSetTextAction() and isEnabled())
                ui.onNode(hasSetTextAction()).performTextReplacement("final.txt")
                tap("确定")
                waitFor(hasContentDescription("条目操作 final.txt"))
                assertTrue(File(dir,"final.txt").isFile)
                assertFalse(File(dir,"draft.txt").exists())
                ui.runOnIdle {history=true}
                tap("notes.txt")
                assertEquals(original,selected)
                icon("条目操作 notes.txt")
                tap("逐行归属")
                waitFor(hasText("助手修改"))
                ui.onNodeWithText("原有 / 外部").assertIsDisplayed()
                tap("关闭")
                icon("条目操作 final.txt")
                tap("撤销这次修改")
                waitFor(hasText("撤销") and isEnabled())
                tap("撤销")
                waitFor(hasText("已撤销这次修改，历史记录仍可查看"))
                assertFalse(File(dir,"final.txt").exists())
                assertTrue(File(dir,"draft.txt").isFile)
                assertEquals(source,notes.readText())
                notes.writeText("外部编辑")
                icon("变更选项")
                tap("核对文件状态")
                waitFor(hasText("版本冲突",substring=true))
                icon("条目操作 notes.txt")
                tap("撤销这次修改")
                waitFor(hasText("当前内容已变化",substring=true))
                ui.onNodeWithText("撤销").assertIsNotEnabled()
                tap("取消")
                assertEquals("外部编辑",notes.readText())
                tap("按对话")
                waitFor(hasText("手动操作"))
                tap("时间线")
                waitFor(hasContentDescription("条目操作 final.txt"))
            }
        }finally{
            journal.clearHistory()
            ws.root.deleteRecursively()
            privateProjectDir(ctx,id).deleteRecursively()
            ctx.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(ctx).edit().remove("root.$id").remove("opened.$id").remove("mode.$id").commit()
        }
    }
}
