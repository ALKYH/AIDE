package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class TokenFlowUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private val context=run.targetContext
    private val id="token-flow-"+UUID.randomUUID()
    private val prefs=context.getSharedPreferences(id,0)
    private val flow=TokenFlow()
    private val visible=mutableStateOf(true)
    private val transcript="你 · 帮我检查这个 Kotlin 项目的构建配置。\n\n"+
        "助手 · 已核对 **应用模块** 和依赖版本。\n\n- Gradle 配置正常\n- 单元测试已通过\n\n"+
        "你 · 接下来检查一下界面。\n\n助手 · 我会先对比浅色与深色主题，再检查滚动时的帧耗时。"
    @After fun cleanup(){context.deleteSharedPreferences(id)}

    private fun scene(dark:Boolean=false,settings:Boolean=false)=ActivityScenario.launch<Studio>(
        Intent(context,Studio::class.java).setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ).onActivity {host->host.setContent {
        AideTheme(prefs,dark){
            GlassNavigationLayout(if(settings)3 else 0,{}){
                if(settings)SettingsPageLayout("个性化",{}){AppearanceSettings(prefs)}
                else CompositionLocalProvider(LocalPanelActive provides visible.value,LocalTokenFlow provides flow){
                    TokenBackdrop(flow)
                    Column(Modifier.fillMaxSize().padding(horizontal=chatGutter()).padding(bottom=LocalDockInset.current)){
                        ChatPage(transcript,"",{},{},false,false,"本地",listOf("本地"),{},{},true,null,
                            mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                    }
                }
            }
        }
    }}

    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("captureSweep")!="yes")return
        ui.waitForIdle()
        android.os.SystemClock.sleep(150)
        val image=run.uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null),"probe-$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG,100,it)
        }
        image.recycle()
    }

    @Test fun colorsRespectThemeAndSeparateSimilarAccents(){
        assertEquals(Color.Blue to Color.Red,tokenHues(Color.Blue,Color.Red,false))
        for(dark in listOf(false,true)){
            val hues=tokenHues(Color.Gray,Color.Gray,dark)
            assertTrue(hues.first.blue>hues.first.red && hues.second.red>hues.second.blue)
            assertNotEquals(Color.Green,tokenHues(Color.Green,Color.Green,dark).second)
        }
    }

    @Test fun enabledByDefaultHonorsOptOutAndDetachesWhenHidden(){
        scene().use {
            ui.waitUntil(3000){flow.inbox!=null}
        }
        prefs.edit().putString("chatTokenFlow","关").commit()
        scene().use {
            ui.waitForIdle()
            assertNull(flow.inbox)
        }
        scene(settings=true).use {
            val toggle=ui.onNodeWithText("对话 Token 流")
            toggle.performScrollTo().assertIsOff()
            ui.mainClock.autoAdvance=false
            try {
                toggle.performClick()
                ui.mainClock.advanceTimeBy(1100)
                toggle.assertIsOn()
                capture("tokens-settings")
                ui.onNodeWithText("流量与速度").performClick()
                ui.mainClock.advanceTimeBy(1100)
                ui.onNodeWithContentDescription("流量刻度",useUnmergedTree=true).performTouchInput {
                    swipe(androidx.compose.ui.geometry.Offset(width*.1f,height*.70f),
                        androidx.compose.ui.geometry.Offset(width*.52f,height*.70f),330)
                }
                ui.mainClock.advanceTimeBy(720)
                capture("tokens-blend")
            }finally {ui.mainClock.autoAdvance=true}
        }
        scene().use {host->
            ui.waitUntil(3000){flow.inbox!=null}
            ui.waitForIdle()
            assertNotNull(flow.scrolling)
            val first=flow.inbox
            host.moveToState(Lifecycle.State.STARTED)
            ui.waitUntil(3000){flow.inbox==null}
            host.moveToState(Lifecycle.State.RESUMED)
            ui.waitUntil(3000){flow.inbox!=null}
            assertNotSame(first,flow.inbox)
            ui.runOnIdle {visible.value=false}
            ui.waitForIdle()
            assertNull(flow.inbox)
            ui.runOnIdle {visible.value=true}
            ui.waitForIdle()
            assertNotNull(flow.inbox)
            prefs.edit().putString("chatTokenFlow","关").apply()
            ui.waitForIdle()
            assertNull(flow.inbox)
        }
        assertNull(flow.scrolling)
    }

    @Test fun adjustBothTabsPersistAndReset(){
        prefs.edit().putString("chatTokenFlow","开").commit()
        scene(settings=true).use {
            ui.onNodeWithText("触感反馈").performScrollTo()
            ui.mainClock.advanceTimeBy(500)
            ui.waitForIdle()
            fun change(title:String){
                val node=ui.onNodeWithContentDescription(title,useUnmergedTree=true)
                node.performScrollTo()
                ui.waitForIdle()
                node.performTouchInput {
                    swipe(androidx.compose.ui.geometry.Offset(width*.32f,height*.7f),
                        androidx.compose.ui.geometry.Offset(width*.88f,height*.7f),350)
                }
                ui.mainClock.advanceTimeBy(300)
                ui.waitForIdle()
            }
            change("像素大小")
            change("不透明度")
            change("拖尾长度")
            capture("style")
            ui.onNodeWithText("流量与速度").performClick()
            ui.mainClock.advanceTimeBy(850)
            change("流动速度")
            change("流量刻度")
            capture("rate")
        }
        val style=TokenStyle.decode(prefs.getString(tokenStyleKey,null))
        assertTrue("settings $style",style.pitch>5 && style.opacity>6 && style.tail!=12 &&
            style.rate>10 && style.bitShare>0)
        scene(settings=true).use {
            ui.onNodeWithContentDescription("重置可视化参数").performScrollTo().performClick()
            ui.mainClock.advanceTimeBy(320)
        }
        assertEquals(TokenStyle(),TokenStyle.decode(prefs.getString(tokenStyleKey,null)))
    }

    @Test fun simultaneousBurstsLeaveAnIdleGridInBothThemes(){
        prefs.edit().putString("chatTokenFlow","开").commit()
        for(dark in listOf(false,true))scene(dark).use {
            ui.waitForIdle()
            assertNotNull(flow.inbox)
            val pulse=TokenPulse(flow)
            val name=if(dark)"dark" else "light"
            ui.mainClock.advanceTimeBy(900)
            ui.mainClock.autoAdvance=false
            try {
                pulse.up("请检查项目。".repeat(300))
                pulse.down("测试结果".repeat(80))
                // Simulate an in-stream report arriving after the upload.
                ui.mainClock.advanceTimeBy(64)
                pulse.observeCache(nativeUsage(org.json.JSONObject(
                    """{"usage":{"prompt_tokens":1800,"prompt_tokens_details":{"cached_tokens":900}}}"""))!!)
                ui.mainClock.advanceTimeBy(128)
                pulse.up("工具回执".repeat(30))
                repeat(8){
                    pulse.down("测试结果")
                    ui.mainClock.advanceTimeBy(32)
                }
                capture("tokens-$name")
                ui.mainClock.advanceTimeBy(3200)
                capture("idle-$name")
                assertNotNull(flow.inbox)
            }finally {ui.mainClock.autoAdvance=true}
        }
    }
}
