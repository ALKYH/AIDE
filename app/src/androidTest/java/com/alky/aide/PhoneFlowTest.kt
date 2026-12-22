package com.alky.aide

import android.content.Intent
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

// Opt-in on a disposable emulator with two launcher apps. Grant Shizuku,
// overlays and phone control in Settings first. Confirm Android sharing once.
class PhoneFlowTest {
    @get:Rule val ui=createEmptyComposeRule()
    @Test fun twoRequestsOneProjection(){
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("phoneFlow")=="1")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val settings=context.getSharedPreferences("studio",0)
        val apps=context.skyTargets()
        val targets=listOf("first","second").map {checkNotNull(apps.resolveApp(args.getString(it).orEmpty()))}
        assertNotEquals(targets.first(),targets.last())
        assertEquals(phoneControl,settings.phoneAccess())
        val guide=context.getSharedPreferences("first-run",0)
        val complete=guide.getBoolean("complete",false)
        guide.edit().putBoolean("complete",true).commit()
        try {
            ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                ui.waitUntil(25000){ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size==1}
                Thread.sleep(1200)
                val binding=SkyBinding.current(context)
                val prefs=context.getSharedPreferences(projectPrefs(binding.project),0)
                for((index,target) in targets.withIndex()){
                    val old=prefs.getString("chat","").orEmpty()
                    ui.onNode(hasSetTextAction()).performTextReplacement("打开 "+target.pkg)
                    ui.waitForIdle()
                    Thread.sleep(500)
                    ui.onNodeWithContentDescription("发送").performClick()
                    ui.waitUntil(80000){
                        prefs.getString("chat","").orEmpty().removePrefix(old).contains("已核验 · 已打开 "+target.label)
                    }
                    assertEquals(binding,SkyBinding.current(context))
                    assertTrue(SkyDeviceService.inConversation(context))
                    Log.i("PhoneFlow","verified request $index")
                    Thread.sleep(1800)
                }
                Thread.sleep(1800)
                settings.setPhoneAccess(phoneOff)
                ui.waitUntil(6000){!SkyDeviceService.inConversation(context)}
                Log.i("PhoneFlow","revocation stopped session")
            }
        }finally {
            context.stopService(Intent(context,SkyDeviceService::class.java))
            settings.setPhoneAccess(phoneControl)
            settings.edit().commit() // Flush pending writes before instrumentation exits.
            guide.edit().putBoolean("complete",complete).commit()
        }
    }
}
