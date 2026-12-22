package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class SkydiveSettingsTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instrument=InstrumentationRegistry.getInstrumentation()
    private val ctx=instrument.targetContext

    private fun screenshot(name:String){
        if(InstrumentationRegistry.getArguments().getString("skyShots")!="1" || !android.os.Build.MODEL.contains("sdk"))return
        Thread.sleep(550)
        val bitmap=instrument.uiAutomation.takeScreenshot()
        ctx.cacheDir.resolve("sky-"+name+".png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        bitmap.recycle()
    }

    @Test fun settingsPreviewConfirmAndDetach(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("skyDemo")=="1")
        val prefs=ctx.getSharedPreferences("sky-test-settings",0)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
        var pending by mutableStateOf<SkyPrompt?>(null)
        val approved=CompletableDeferred<Boolean>()
        lateinit var session:SandboxSession
        fun awaitText(label:String) {
            ui.waitUntil(18000){
                try {ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}
                catch(e:IllegalStateException){if(!e.message.orEmpty().contains("No compose hierarchies"))throw e;false}
            }
        }
        fun click(label:String){
            awaitText(label)
            if(label=="执行一次" || label=="关闭预览"){
                // Use Android input on the test emulator, not semantic clicks through PiP.
                ui.onNodeWithText(label).assertIsDisplayed()
                val root=instrument.uiAutomation.rootInActiveWindow
                assertEquals(ctx.packageName,root.packageName.toString())
                val center=ui.onNodeWithText(label).fetchSemanticsNode().boundsInWindow.center
                val rect=android.graphics.Rect().also {root.getBoundsInScreen(it)}
                val x=rect.left+center.x
                val y=rect.top+center.y
                assertTrue(rect.contains(x.toInt(),y.toInt()))
                val now=android.os.SystemClock.uptimeMillis()
                for(kind in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)){
                    val event=android.view.MotionEvent.obtain(now,android.os.SystemClock.uptimeMillis(),kind,
                        x,y,0)
                    event.source=android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try{assertTrue(instrument.uiAutomation.injectInputEvent(event,true))}finally{event.recycle()}
                }
            }else ui.onNodeWithText(label).performClick()
        }
        ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario->
            scenario.onActivity { activity->
                session=SandboxSession(Workspace(activity,"41696465-0000-4734-8461-000000001000"),scope)
                activity.setContent {
                    AideTheme(prefs,false){
                        Surface {
                            SettingsPageLayout("助手权限",null){AssistantPermissions(prefs,session)}
                        }
                        DialogRequest(pending){prompt->SkydiveConfirmation(prompt){approved.complete(it)}}
                    }
                }
            }
            try {
                click("连接并打开应用")
                awaitText("本次连接启用 phone-use")
                click("本次连接启用 phone-use")
                click("允许发送画面和控件")
                click("允许逐步操作")
                ui.runOnIdle {assertTrue(session.skydiveEnabled && session.allowInput)}
                screenshot("settings")
                click("本机预览")
                awaitText("关闭预览")
                screenshot("preview")
                click("关闭预览")
                val result=scope.async {
                    val port=AndroidSkydive(session){toolGroups.values.flatten().toSet()}
                    val turn=SkydiveTurn(port,android.os.SystemClock::elapsedRealtime)
                    val f=turn.execute("first","skydive_observe",JSONObject()){false}.frame
                    val (l,t,r,b)=f.controls.lines().first {it.endsWith("] Count")}
                        .substringAfter("[").substringBefore("]").split(",").map(String::toInt)
                    val args=JSONObject().put("x",(l+r)/2).put("y",(t+b)/2).put("frame",f.id)
                    turn.execute("second","skydive_tap",args){prompt->
                        pending=prompt
                        try {approved.await()} finally {pending=null}
                    }
                }
                awaitText("执行一次")
                screenshot("confirm")
                click("执行一次")
                val reply=runBlocking {withTimeout(12000){result.await()}}
                assertTrue("Count = 1" in reply.frame.controls)
                click("断开调试连接")
                ui.runOnIdle {assertFalse(session.ready || session.skydiveEnabled || session.allowInput || session.allowInspect)}
            }finally{
                instrument.runOnMainSync {session.close();scope.cancel()}
            }
        }
    }
}
