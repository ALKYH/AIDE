package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class ChatRailUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private val context=run.targetContext
    private val id="rail-"+UUID.randomUUID()
    private val prefs=context.getSharedPreferences(id,0)
    private val timeline=ChatTimeline(prefs)
    private val rail get()=ui.onNodeWithContentDescription("对话时间线")
    @After fun cleanup(){context.deleteSharedPreferences(id)}

    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("captureSweep")!="yes")return
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(620)
        ui.waitForIdle()
        android.os.SystemClock.sleep(480)
        val image=run.uiAutomation.takeScreenshot()
        java.io.File(context.getExternalFilesDir(null),"probe-$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG,100,it)
        }
        image.recycle()
    }

    private fun history(dark:Boolean=false,record:Boolean=true,turns:Int=60,narrow:Boolean=false,vary:Boolean=false):ActivityScenario<Studio>{
        val saved=prefs.edit()
        val history=buildString {
            repeat(turns){i->
                if(isNotEmpty())append("\n\n")
                if(record){
                    val amount=1400L+(i*3389L)%9300
                    val parts=TokenParts(amount*3,(i*1267L)%22000,1820+i*80L,(i*1707L)%9500)
                    saved.putString(timeline.turnKey(length),"turn-$i")
                    saved.putString("tokens.turn-$i",TurnUsage(parts,ContextUsage(parts.total,128000),false).encode())
                }
                if(vary){
                    append("你 · ${i+1} · 检查模块 ${i+1} 的构建配置")
                    append("\n\n助手 · 已核对本轮变更。")
                    if(i%4==0)append("\n\n- 对齐依赖和版本约束\n- 检查源码目录及构建产物".repeat(4))
                    if(i%4==2)append("\n\n工具 · 读取文件 · build.gradle.kts\n\n助手 · 未发现错误，可以继续构建。")
                    return@repeat
                }
                append("你 · ${i+1} · 检查编辑器的滚动体验")
                append("\n\n助手 · 已检查 **滚动和手势**。当前视口保留原有位置，编辑器可继续使用。\n\n- 保留选区和光标\n- 避开输入法与导航栏")
            }
        }
        saved.commit()
        val actions=TimelineActions(timeline,false,{},null,"",{},{emptyList()},{_,_->},null,{})
        return ActivityScenario.launch<Studio>(
            Intent(context,Studio::class.java).setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ).onActivity {host->host.setContent {
            AideTheme(prefs,dark){
                CompositionLocalProvider(LocalTimeline provides actions){
                    GlassNavigationLayout(0,{},modifier=if(narrow)Modifier.size(318.dp,500.dp) else Modifier){
                        Column(Modifier.fillMaxSize().padding(horizontal=chatGutter()).padding(bottom=LocalDockInset.current)){
                            ChatPage(history,"",{},{},false,false,"本地",listOf("本地"),{},{},true,null,
                                mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                        }
                    }
                }
            }
        }}
    }

    private fun expand(){
        rail.performTouchInput {
            val from=Offset(centerX,height*.72f)
            swipe(from,Offset(centerX-300f,height*.50f),390)
        }
        ui.waitForIdle()
    }

    @Test fun scrubAndPullOpenSelectsRealTurnsAndRestores(){
        history().use {
            rail.assertExists()
            ui.waitForIdle()
            capture("resting")
            rail.performTouchInput {
                down(Offset(centerX,height*.95f))
                moveTo(Offset(centerX,height*.32f),200)
            }
            ui.waitForIdle()
            capture("points")
            rail.performTouchInput {up()}
            ui.onNodeWithContentDescription("回到底部").assertIsDisplayed()
            expand()
            ui.onNodeWithText("上下文窗口").assertIsDisplayed()
            rail.performSemanticsAction(SemanticsActions.SetProgress){assertTrue(it(30f))}
            ui.onNodeWithText("第 31 轮").assertIsDisplayed()
            capture("heat")
            ui.waitUntil(4000){ui.onAllNodesWithText("128,000",substring=true).fetchSemanticsNodes().isNotEmpty()}
            rail.performTouchInput {click(Offset(centerX,1f))}
            ui.onNodeWithText("第 1 轮").assertIsDisplayed()
            ui.onNodeWithContentDescription("收起时间线").performClick()
            ui.onNodeWithText("上下文窗口").assertDoesNotExist()
            ui.onNodeWithContentDescription("回到底部").performClick()
            ui.waitForIdle()
            ui.onNodeWithContentDescription("回到底部").assertDoesNotExist()
        }
    }

    @Test fun darkPanelUpdatesLiveAndSwipeRightCollapses(){
        history(dark=true).use {
            expand()
            rail.performSemanticsAction(SemanticsActions.SetProgress){assertTrue(it(30f))}
            capture("night")
            ui.waitUntil(4000){ui.onAllNodesWithText("缓存命中").fetchSemanticsNodes().isNotEmpty()}
            val stats=TurnUsage(TokenParts(98765,12,380,22),ContextUsage(99179,128000),false)
            timeline.saveUsage("turn-30",stats)
            ui.waitUntil(4000){ui.onAllNodesWithText("98,765").fetchSemanticsNodes().isNotEmpty()}
            rail.performTouchInput {swipe(Offset(2f,centerY),Offset(width+45f,centerY),320)}
            ui.onNodeWithText("上下文窗口").assertDoesNotExist()
        }
    }

    @Test fun shortViewportAndLongHistorySupportClosingAndResuming(){
        history(turns=420,narrow=true).use {
            rail.performClick()
            ui.onNodeWithText("上下文窗口").assertIsDisplayed()
            rail.performSemanticsAction(SemanticsActions.SetProgress){assertTrue(it(299f))}
            ui.waitUntil(5000){ui.onAllNodesWithText("第 300 轮").fetchSemanticsNodes().isNotEmpty()}
            capture("narrow")
            rail.performSemanticsAction(SemanticsActions.OnClick){assertTrue(it())}
            ui.onNodeWithText("上下文窗口").assertDoesNotExist()
            rail.performTouchInput {swipe(Offset(centerX,10f),Offset(centerX,height-1f),400)}
            ui.waitForIdle()
            ui.onNodeWithContentDescription("回到底部").assertDoesNotExist()
        }
    }

    @Test fun missingUsageIsNotZeroAndAccessibilityCanSeek(){
        history(record=false,turns=7).use {
            rail.performClick()
            ui.onNodeWithText("本轮没有用量记录").assertIsDisplayed()
            rail.performSemanticsAction(SemanticsActions.SetProgress){assertTrue(it(0f))}
            ui.onNodeWithText("第 1 轮").assertIsDisplayed()
            ui.onNodeWithText("输入").assertDoesNotExist()
            ui.onNodeWithContentDescription("收起时间线").performClick()
            capture("first")
            val axis=ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
            assertEquals(0f,axis.value(),.0001f)
        }
    }

    @Test fun midPullMovesOnlyTheListAndScrubbingBlursItThenSettles(){
        history(vary=true).use {
            val list=ui.onNode(hasScrollToIndexAction())
            val field=ui.onNodeWithContentDescription("消息")
            ui.waitForIdle()
            val regular=list.fetchSemanticsNode().boundsInRoot
            val original=field.fetchSemanticsNode().boundsInRoot
            ui.mainClock.autoAdvance=false
            try{
                rail.performTouchInput {
                    down(Offset(centerX,height*.80f))
                    moveBy(Offset(-89f,0f),40L)
                }
                ui.mainClock.advanceTimeBy(220)
                val partial=list.fetchSemanticsNode().boundsInRoot
                assertTrue("the list didn't follow the pull",partial.width<regular.width)
                captureFrame("partial")
                rail.performTouchInput {moveBy(Offset(-174f,0f),60L)}
                ui.mainClock.advanceTimeBy(650)
                ui.waitForIdle()
                val open=list.fetchSemanticsNode().boundsInRoot
                assertTrue(open.width<partial.width)
                assertTrue(open.center.x<regular.center.x)
                assertEquals(original,field.fetchSemanticsNode().boundsInRoot)
                captureFrame("mixed")
                repeat(5){
                    rail.performTouchInput {moveBy(Offset(0f,-height*.055f),16L)}
                    ui.mainClock.advanceTimeByFrame()
                    ui.waitForIdle()
                }
                captureFrame("moving")
                ui.mainClock.advanceTimeBy(520)
                captureFrame("steady")
                rail.performTouchInput {up()}
                ui.mainClock.advanceTimeBy(430)
                ui.onNodeWithContentDescription("收起时间线").performClick()
                ui.mainClock.advanceTimeBy(750)
                assertEquals(regular,list.fetchSemanticsNode().boundsInRoot)
            }finally{ui.mainClock.autoAdvance=true}
        }
    }

    private fun captureFrame(name:String){
        if(InstrumentationRegistry.getArguments().getString("captureSweep")!="yes")return
        ui.waitForIdle()
        run.waitForIdleSync()
        android.os.SystemClock.sleep(220)
        val image=run.uiAutomation.takeScreenshot()
        java.io.File(context.getExternalFilesDir(null),"probe-$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG,100,it)
        }
        image.recycle()
    }
}
