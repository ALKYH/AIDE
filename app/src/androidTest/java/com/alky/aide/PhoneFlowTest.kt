package com.alky.aide

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

// Opt-in on a disposable emulator with two launcher apps. Grant a control channel,
// overlays and phone control in Settings first. Only -e share 1 requires capture consent.
class PhoneFlowTest {
    @get:Rule val ui=createEmptyComposeRule()
    @Test fun consecutiveChatRequests(){
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("phoneFlow")=="1")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val settings=context.getSharedPreferences("studio",0)
        val access=args.getString("access")=="1"
        if(access)InstrumentationRegistry.getInstrumentation().getUiAutomation(
            android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val rounds=args.getString("rounds")?.toInt()?.coerceIn(1,20) ?: 1
        val share=args.getString("share")=="1"
        val oldShare=settings.getString("phone.share",null)
        val oldChannel=settings.getString("phone.channel",null)
        val apps=context.skyTargets()
        val targets=listOf("first","second").map {checkNotNull(apps.resolveApp(args.getString(it).orEmpty()))}
        assertNotEquals(targets.first(),targets.last())
        assertEquals(phoneControl,settings.phoneAccess())
        val guide=context.getSharedPreferences("first-run",0)
        val complete=guide.getBoolean("complete",false)
        guide.edit().putBoolean("complete",true).commit()
        try {
            settings.edit().putString("phone.share",if(share)"on" else "off")
                .putString("phone.channel",if(access)"无障碍" else if(args.getString("root")=="1")"Root" else "Shizuku").commit()
            if(access && SkyAccessibility.connected==null){
                // Starting instrumentation kills the service process. Allow the
                // tester to reconnect it through Android's own settings UI.
                context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ui.waitUntil(90000){SkyAccessibility.connected!=null}
            }
            ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                ui.waitUntil(25000){ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size==1}
                Thread.sleep(1200)
                val binding=SkyBinding.current(context)
                val prefs=context.getSharedPreferences(projectPrefs(binding.project),0)
                val requests=targets.map {"打开 "+it.pkg to "已核验 · 已打开 "+it.label}.toMutableList()
                if(args.getString("tap")=="1")requests+=("打开 Sky Test，点击 Count" to "已向「Count」发送 1 次点击")
                repeat(rounds){round->for((index,pair) in requests.withIndex()){
                    val old=prefs.getString("chat","").orEmpty()
                    ui.onNode(hasSetTextAction()).performTextReplacement(pair.first)
                    ui.waitForIdle()
                    Thread.sleep(500)
                    val start=SystemClock.elapsedRealtime()
                    ui.onNodeWithContentDescription("发送").performClick()
                    ui.waitUntil(if(share)80000 else 18000){
                        val latest=prefs.getString("chat","").orEmpty()
                        latest!=old && latest.substringAfterLast("你 · ").contains(pair.second)
                    }
                    assertEquals(binding,SkyBinding.current(context))
                    assertTrue(SkyDeviceService.inConversation(context))
                    Log.i("PhoneFlow","verified round=$round request=$index ms=${SystemClock.elapsedRealtime()-start} share=$share access=$access")
                    Thread.sleep(1800)
                }}
                Thread.sleep(1800)
                settings.setPhoneAccess(phoneOff)
                ui.waitUntil(6000){!SkyDeviceService.inConversation(context)}
                Log.i("PhoneFlow","revocation stopped session")
            }
        }finally {
            context.stopService(Intent(context,SkyDeviceService::class.java))
            settings.setPhoneAccess(phoneControl)
            settings.edit().putString("phone.share",oldShare).putString("phone.channel",oldChannel).commit() // Flush pending writes before instrumentation exits.
            guide.edit().putBoolean("complete",complete).commit()
        }
    }
}
