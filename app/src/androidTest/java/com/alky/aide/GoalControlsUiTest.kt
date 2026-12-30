package com.alky.aide

import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt in with -e goalProbe yes on a clean, disposable emulator. No model credentials. */
class GoalControlsUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val app=InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs=app.getSharedPreferences(projectPrefs("default"),0)
    private val title="周末清单核对"
    private val seed="你 · $title\n\n助手 · "+("先核对物品清单，再确认出发时间和交通路线。".repeat(28))+
        "\n\n你 · 还有哪些待办？\n\n助手 · 记得查看天气。"
    private val draft="这条草稿尚未发送"
    private val objective="核对出发前的清单，并列出尚未确认的事项"
    private val message=hasContentDescription("消息")
    private val goal=hasContentDescription("查看目标进度")
    private val history=hasContentDescription("对话历史")

    private fun node(matcher:SemanticsMatcher):SemanticsNodeInteraction {
        val matches=ui.onAllNodes(matcher)
        ui.waitUntil(15_000){matches.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return matches.onFirst()
    }
    private fun tap(label:String)=node(hasText(label) and isEnabled()).performClick()
    private fun type(matcher:SemanticsMatcher,value:String){
        node(hasSetTextAction() and (matcher or hasAnyAncestor(matcher))).performTextReplacement(value)
        Espresso.closeSoftKeyboard()
        ui.waitForIdle()
    }
    private fun read()=ChatGoal.decode(prefs.getString("chat.goal.first",null))
    private fun status(expected:GoalStatus){
        node(hasText("目标 · "+expected.label)).assertIsDisplayed()
        ui.waitUntil(5000){read()?.status==expected}
    }
    private fun checkCompression(){
        val timeline=ChatTimeline(prefs)
        type(message,draft)
        node(hasContentDescription("添加上下文与操作")).performClick()
        node(hasText("压缩上下文")).performScrollTo().performClick()
        node(hasText("压缩上下文？")).assertExists()
        tap("取消")
        node(hasText("目标模式")).performScrollTo().performClick()
        node(message and hasText(draft)).assertExists()
        assertNull(timeline.compressionInfo(seed))
        assertEquals(seed,prefs.getString("chat",null))
        node(hasContentDescription("设置对话目标")).assertIsDisplayed()
        node(history and isEnabled()).performClick()
        node(hasContentDescription("线程选项")).performClick()
        tap("压缩上下文")
        tap("压缩")
        ui.waitUntil(15_000){timeline.compressionInfo(seed)!=null}
        val summary=checkNotNull(timeline.compressionInfo(seed))
        assertFalse(summary.online)
        assertTrue(summary.before>summary.after)
        assertEquals(seed,prefs.getString("chat",null))
        node(message and hasText(draft)).assertExists()
        type(message,"")
    }
    private fun createAndControl(){
        node(hasContentDescription("设置对话目标")).performClick()
        type(hasContentDescription("目标与验收条件"),objective)
        type(hasContentDescription("Token 预算"),"0")
        node(hasText("保存目标")).assertIsNotEnabled()
        type(hasContentDescription("Token 预算"),"8000")
        tap("保存目标")
        status(GoalStatus.Ready)
        assertEquals(objective,read()?.objective)
        assertEquals(8000L,read()?.budget)
        node(goal).performClick()
        tap("暂停")
        status(GoalStatus.Paused)
        val before=prefs.getString("chat",null)
        tap("继续")
        ui.waitUntil(15_000){prefs.getString("chat",null)!=before}
        node(history and isEnabled()).assertExists()
        // A local assistant reports the current checkpoint. It cannot run an online goal loop.
        status(GoalStatus.Paused)
        assertTrue(prefs.getString("chat","").orEmpty().startsWith(seed))
        assertEquals(objective,read()?.objective)
    }
    private fun switchThreads(){
        node(history and isEnabled()).performClick()
        node(hasContentDescription("线程选项")).performClick()
        node(hasText("新对话")).performClick()
        ui.waitUntil(8000){prefs.getString("chatThread","first")!="first"}
        val other=ChatTimeline(prefs)
        assertNull(other.compressionInfo(seed))
        assertFalse(ChatGoal.decode(prefs.getString("chat.goal."+other.thread,null))?.selected==true)
        node(hasContentDescription("对话模式，当前执行")).performClick()
        tap("目标")
        node(hasContentDescription("关闭执行设置")).performClick()
        node(hasContentDescription("设置对话目标")).assertIsDisplayed()
        ui.onAllNodes(goal).assertCountEquals(0)
        assertEquals(objective,read()?.objective)
        node(history and isEnabled()).performClick()
        tap(title)
        ui.waitUntil(8000){prefs.getString("chatThread",null)=="first"}
        status(GoalStatus.Paused)
        assertNotNull(other.compressionInfo(prefs.getString("chat","").orEmpty()))
    }
    private fun finishAndClear(){
        node(goal).performClick()
        tap("标为完成")
        status(GoalStatus.Complete)
        node(goal).performClick()
        node(hasContentDescription("清除目标")).performClick()
        tap("取消")
        node(hasText("当前目标")).assertExists()
        assertEquals(objective,read()?.objective)
        val before=prefs.getString("chat",null)
        node(hasContentDescription("清除目标")).performClick()
        tap("清除")
        node(hasContentDescription("对话模式，当前执行")).assertExists()
        ui.waitUntil(5000){read()==null}
        assertEquals(before,prefs.getString("chat",null))
    }

    @Test fun localGoalAndCompressionStayInTheOriginalChat(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("goalProbe")=="yes")
        check(app.getSharedPreferences("projects",0).getString("active","default")=="default")
        check(!prefs.contains("url") && !prefs.contains("chat") && !prefs.contains("chatThread"))
        check(!WorkspaceStorage.prefs(app).contains("opened.default"))
        check(app.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit())
        check(prefs.edit().putString("chatModel",offlineModel).putString("chat",seed).commit())
        ActivityScenario.launch<Studio>(Intent(app,Studio::class.java).setAction(Intent.ACTION_SEND)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            checkCompression()
            createAndControl()
            switchThreads()
            finishAndClear()
        }
    }
}
