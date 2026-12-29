package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.json.JSONObject

/** Synthetic settings and frames only. No display, access request or real input injection. */
class PhoneDisplayUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val app=InstrumentationRegistry.getInstrumentation().targetContext

    private fun show(content:@Composable ()->Unit)=ActivityScenario.launch<Studio>(
        Intent(app,Studio::class.java).setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ).onActivity {host->
        host.setContent {AideTheme(app.getSharedPreferences("test-agent-theme",0),false){content()}}
    }

    @Test fun changingDisplaysPreservesAccessAndSharingPreferences(){
        assumeTrue(Build.VERSION.SDK_INT>=34)
        val key="test-display-"+UUID.randomUUID()
        val prefs=app.getSharedPreferences(key,0)
        try {
            prefs.edit().putString("phone.share","on").putString("phone.voice","on")
                .putString("phone.channel","无障碍").apply()
            show {SettingsPageLayout("手机操作",null){PhoneSettings(prefs,{})}}.use {
                ui.onNodeWithText("主屏").assertIsSelected()
                ui.onNodeWithText("虚拟屏").performClick()
                ui.onNodeWithText("虚拟屏").assertIsSelected()
                ui.onNodeWithText("悬浮窗").assertDoesNotExist()
                ui.onNodeWithText("虚拟屏悬浮窗").assertExists()
                ui.onNodeWithText("共享屏幕画面").assertDoesNotExist()
                ui.onNodeWithText("悬浮窗语音").assertDoesNotExist()
                ui.onNodeWithText("窗口视觉兜底").assertExists()
                ui.onNodeWithText("查看与接管").assertExists()
                assertTrue(prefs.usePhoneDisplay() && prefs.controlsOnly())
                assertEquals("无障碍",prefs.getString("phone.channel",null))
                assertEquals(phoneOff,prefs.phoneAccess())
                ui.onNodeWithText("主屏").performClick()
                ui.onNodeWithText("共享屏幕画面").assertExists()
                ui.onNodeWithText("虚拟屏悬浮窗").assertDoesNotExist()
                assertFalse(prefs.usePhoneDisplay() || prefs.controlsOnly())
                assertEquals("on",prefs.getString("phone.voice",null))
            }
        }finally {app.deleteSharedPreferences(key)}
    }

    @Test fun onlyTheOriginatingToolCanApproveTakeOverAndResume(){
        assumeTrue(Build.HARDWARE=="ranchu" && PhoneDisplayControl.session.value==null)
        val key="test-phone-card-"+UUID.randomUUID()
        val timeline=ChatTimeline(app.getSharedPreferences(key,0))
        val id=timeline.startCall(phoneTool,JSONObject().put("task","测试接管"),"turn")
        // A disconnected transport prevents this synthetic preview from ever reaching a device.
        val transport=object:VirtualScreenTransport {
            override val alive=false
            override fun open()=error("no device")
            override fun call(op:Int,pkg:String,uid:Int,x:Int,y:Int,endX:Int,endY:Int)=error("no device")
            override fun close(){}
        }
        val display=ui.runOnUiThread {
            PhoneDisplay(app,SkyLaunch(false,offlineModel,"","",false,ModelEngine.Native,virtual=true),
                VirtualScreen(transport,3),SkyAccessibility())
        }
        val scope=CoroutineScope(Dispatchers.Default+SupervisorJob())
        val stop=CompletableDeferred<Unit>()
        val session=PhoneDisplaySession(id,display,scope,{stop.complete(Unit)},{})
        val runs=AtomicInteger()
        var card by mutableStateOf("different")
        try {
            session.attach()
            show {
                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                    var expanded by remember {mutableStateOf(false)}
                    ToolActivityCard(card,timeline,toolRecord(timeline,id),false,expanded){expanded=!expanded}
                }
            }.use {
                val floating=ui.onNodeWithContentDescription("打开虚拟屏悬浮窗")
                ui.onNodeWithText("实时预览").assertDoesNotExist()
                floating.assertDoesNotExist()
                ui.runOnIdle {card=id}
                ui.onNodeWithText("实时预览").performClick()
                ui.onNodeWithText("接管").assertIsDisplayed()
                floating.assertIsDisplayed().assertIsEnabled()
                assertFalse(session.floating.value)
                val approval=scope.async {session.ask("确认执行本次测试")}
                ui.waitUntil(5000){session.prompt.value!=null}
                floating.assertIsDisplayed()
                ui.onNodeWithContentDescription("核对虚拟屏画面").performClick()
                ui.onNodeWithText("允许一次").assertDoesNotExist()
                ui.onNodeWithContentDescription("放大虚拟屏").performClick()
                ui.onNodeWithContentDescription("关闭放大预览").assertIsDisplayed()
                floating.assertIsDisplayed().assertIsEnabled()
                ui.onNodeWithText("允许一次").assertDoesNotExist()
                ui.onNodeWithText("等待可预览画面").assertIsDisplayed()
                ui.onNodeWithText("返回请求").performClick()
                floating.assertIsDisplayed()
                ui.onNodeWithText("允许一次").performClick()
                assertTrue(runBlocking {withTimeout(5000){approval.await()}})
                scope.launch {
                    session.drive(SkyProgress("test"){android.os.SystemClock.elapsedRealtime()},{}){
                        runs.incrementAndGet()
                        awaitCancellation()
                    }
                }
                ui.waitUntil(5000){runs.get()==1}
                ui.onNodeWithText("接管").performClick()
                ui.waitUntil(5000){session.manual.value && session.canResume.value}
                ui.onNodeWithContentDescription("虚拟屏返回").assertIsNotEnabled()
                ui.onNodeWithContentDescription("关闭放大预览").performClick()
                ui.runOnIdle {
                    assertTrue(session.manual.value)
                    assertFalse(session.floating.value)
                }
                floating.assertIsDisplayed()
                ui.onNodeWithContentDescription("放大虚拟屏").performClick()
                ui.onNodeWithContentDescription("停止手机操作").assertIsDisplayed()
                ui.onNodeWithText("继续").performClick()
                ui.waitUntil(5000){!session.manual.value && runs.get()==2}
                ui.onNodeWithContentDescription("停止手机操作").performClick()
                assertTrue(stop.isCompleted)
            }
        }finally {
            session.close()
            scope.cancel()
            app.deleteSharedPreferences(key)
        }
    }

    @Test fun manualInputTracksImageBoundsAndCancelsIncompleteGestures(){
        val sent=mutableListOf<FloatArray>()
        var manual by mutableStateOf(false)
        var window by mutableIntStateOf(4)
        var frame by mutableStateOf(Bitmap.createBitmap(90,160,Bitmap.Config.ARGB_8888))
        show {
            Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                Box(Modifier.size(220.dp).testTag("box"),contentAlignment=Alignment.Center){
                    PhoneFrameSurface(frame,manual,window){x,y,endX,endY->sent.add(floatArrayOf(x,y,endX,endY))}
                }
            }
        }.use {
            ui.onNodeWithContentDescription("虚拟屏实时预览").performTouchInput {click()}
            ui.runOnIdle {manual=true}
            ui.onNodeWithTag("box").performTouchInput {click(Offset(5f,centerY))}
            val image=ui.onNodeWithContentDescription("已接管虚拟屏，点按或滑动以操作")
            image.performTouchInput {down(center);cancel()}
            image.performTouchInput {down(center);moveTo(Offset(width+15f,centerY));up()}
            image.performTouchInput {down(center)}
            ui.runOnIdle {window=8}
            image.performTouchInput {up()}
            ui.runOnIdle {assertTrue(sent.isEmpty())}
            image.performTouchInput {click(Offset(width*.25f,height*.75f))}
            image.performTouchInput {down(Offset(centerX,height*.9f))}
            ui.runOnIdle {frame=Bitmap.createBitmap(90,160,Bitmap.Config.ARGB_8888)}
            image.performTouchInput {moveTo(Offset(centerX,height*.1f));up()}
            ui.runOnIdle {
                assertEquals(2,sent.size)
                assertArrayEquals(floatArrayOf(.25f,.75f,.25f,.75f),sent.first(),.02f)
                assertArrayEquals(floatArrayOf(.5f,.9f,.5f,.1f),sent.last(),.02f)
            }
        }
    }
}
