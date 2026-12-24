package com.alky.aide

import android.content.Intent
import android.graphics.Color as Pixel
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class ScrollMotionUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private fun show(content:@Composable ()->Unit):ActivityScenario<Studio>{
        val context=run.targetContext
        return ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity {host->
            host.setContent {AideTheme(context.getSharedPreferences("scroll-motion",0),false){
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)){content()}
            }}
        }
    }
    private fun move(list:SemanticsNodeInteraction,fraction:Float){
        list.performTouchInput {moveBy(Offset(0f,-height*fraction),16)}
        ui.mainClock.advanceTimeByFrame()
        ui.waitForIdle()
    }

    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("captureChatMotion")!="yes")return
        ui.waitForIdle()
        run.waitForIdleSync()
        android.os.SystemClock.sleep(450)
        val image=run.uiAutomation.takeScreenshot()
        run.targetContext.openFileOutput("motion-$name.png",0).use {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        image.recycle()
    }

    @Test fun conversationKeepsDraftAndControlsSharpWhileReading(){
        val history=(1..18).joinToString("\n\n"){i->
            "你 · 检查第 $i 个模块的配置\n\n工具 · 读取文件 · Main.kt\n\n"+
                "助手 · **构建检查 · $i**\n\n已核对模块的依赖声明和版本，当前配置可以正常构建。下一步可以运行单元测试。"
        }
        val draft="继续检查依赖"
        show {
            Column(Modifier.fillMaxSize()){
                ChatPage(history,draft,{},{},false,false,"本地",listOf("本地"),{},{},true,null,
                    mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
            }
        }.use {
            val list=ui.onNode(hasScrollToIndexAction())
            val send=ui.onNodeWithContentDescription("发送")
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            list.performTouchInput {down(Offset(width/2f,height*.06f))}
            move(list,-.045f)
            ui.mainClock.advanceTimeBy(620)
            val before=send.fetchSemanticsNode().boundsInRoot
            repeat(6){move(list,-.113f)}
            capture("fast")
            val moving=send.fetchSemanticsNode().boundsInRoot
            ui.mainClock.advanceTimeBy(220)
            capture("rest")
            assertEquals(before,moving)
            assertEquals(moving,send.fetchSemanticsNode().boundsInRoot)
            list.performTouchInput {up()}
            ui.mainClock.autoAdvance=true
            ui.onNodeWithContentDescription("消息").assertTextContains(draft)
            ui.onNodeWithContentDescription("回到底部").assertIsDisplayed()
        }
    }

    @Test fun scrollingOnlyAnInnerLogKeepsTheTimelineSharp(){
        assumeTrue(Build.VERSION.SDK_INT>=31)
        val state=LazyListState()
        lateinit var scene:GraphicsLayer
        show {
            scene=rememberGraphicsLayer()
            LazyColumn(Modifier.fillMaxSize().chatBackdrop(scene,state),state=state){
                item {
                    Column(Modifier.height(320.dp).fillMaxWidth().testTag("log").verticalScroll(rememberScrollState())){
                        repeat(100){Spacer(Modifier.fillMaxWidth().height(32.dp))}
                    }
                }
                items(18){Spacer(Modifier.height(64.dp))}
            }
        }.use {
            val log=ui.onNodeWithTag("log")
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            log.performTouchInput {down(Offset(width/2f,height*.94f))}
            repeat(4){move(log,.18f)}
            val axis=log.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(axis.value()>0f)
            ui.runOnIdle {assertNull(scene.renderEffect);assertEquals(0,state.firstVisibleItemScrollOffset)}
            log.performTouchInput {up()}
            ui.mainClock.autoAdvance=true
        }
    }

    @Test fun sharpWhileReadingAndAfterStoppingButSoftDuringFastMotion()=checkViewport(false)
    @Test fun compactAssistantWorksWithoutGlassCapture()=checkViewport(true)

    private fun checkViewport(compact:Boolean){
        assumeTrue(Build.VERSION.SDK_INT>=31)
        val state=LazyListState(30)
        lateinit var scene:GraphicsLayer
        show {
            scene=rememberGraphicsLayer()
            LazyColumn(Modifier.fillMaxSize().testTag("timeline").chatBackdrop(if(compact)null else scene,state)
                .conversationEdges(state,compact),state=state){
                items(160){i->
                    Spacer(Modifier.fillMaxWidth().height(24.dp).background(if(i%2==0)Color.Black else Color.White))
                }
            }
        }.use {
            val list=ui.onNodeWithTag("timeline")
            fun contrast():Int {
                val pixels=list.captureToImage().asAndroidBitmap()
                fun pixel(y:Int)=Pixel.red(pixels.getPixel(pixels.width/2,y))
                return (pixels.height/4..pixels.height*3/4).maxOf {abs(pixel(it)-pixel(it-1))}
            }
            val sharp=contrast()
            assertTrue("rest=$sharp",sharp>220)
            ui.mainClock.autoAdvance=false
            list.performTouchInput {down(Offset(width/2f,height*.94f))}
            repeat(6){move(list,.011f)}
            ui.runOnIdle {assertNull(scene.renderEffect)}
            repeat(6){move(list,.112f)}
            if(!compact)ui.runOnIdle {assertNotNull("fast drag should filter the visible list",scene.renderEffect)}
            val blurred=contrast()
            android.util.Log.i("ScrollMotionTest","contrast sharp=$sharp, fast=$blurred")
            assertTrue("fast=$blurred, rest=$sharp",blurred<sharp*.83f)
            list.performTouchInput {up()}
            ui.mainClock.advanceTimeBy(64)
            ui.runOnIdle {assertTrue(state.isScrollInProgress);if(!compact)assertNotNull(scene.renderEffect)}
            ui.mainClock.autoAdvance=true
            ui.waitForIdle()
            ui.runOnIdle {assertNull(scene.renderEffect)}
            assertEquals(sharp,contrast())
            ui.runOnIdle {state.requestScrollToItem(40)}
            ui.waitForIdle()
            ui.runOnIdle {assertNull(scene.renderEffect)}
        }
    }
}
