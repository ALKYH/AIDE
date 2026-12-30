package com.alky.aide

import android.content.Intent
import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class RuntimeSettingsTest {
    @get:Rule val ui=createEmptyComposeRule()
    private fun locate(matcher:SemanticsMatcher):SemanticsNodeInteraction {
        val rows=ui.onAllNodes(matcher)
        try{ui.waitUntil(16000){rows.fetchSemanticsNodes().isNotEmpty()}}
        catch(failure:ComposeTimeoutException){
            throw AssertionError("Missing $matcher in settings\n"+ui.onRoot().printToString(maxDepth=12),failure)
        }
        ui.waitForIdle()
        return rows.onFirst()
    }
    private fun tap(text:String){locate(hasText(text) and hasClickAction()).performScrollTo().performSemanticsAction(SemanticsActions.OnClick); ui.waitForIdle()}
    private fun back(){locate(hasContentDescription("返回")).performClick();ui.waitForIdle()}

    @Test fun runtimeInventoryAndSettingsNavigation() {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(Build.HARDWARE=="ranchu" && args.getString("runtimeProbe")=="yes")
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val prefs=app.getSharedPreferences("studio",0)
        check(!prefs.contains("url") && !prefs.contains("chat"))
        app.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        ActivityScenario.launch<Studio>(Intent(app,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            locate(hasContentDescription("设置") or hasText("设置")).performClick()
            tap(runtimePage)
            locate(hasText("脚本与终端"))
            locate(hasText("已就绪",substring=true))
            tap("MicroPython")
            locate(hasText("运行引擎"))
            back()
            tap("Codex")
            locate(hasText("本机运行库"))
            back()
            tap(remoteRuntimePage)
            locate(hasText("AIDE Bridge"))
            back()
            tap(extensionToolsPage)
            tap(pythonExtensionsPage)
            locate(hasText("运行组件"))
            back()
            locate(hasText(toolCatalogPage))
            back()
            locate(hasText("MicroPython"))
            back()
            locate(hasText("个性化"))
            assertFalse(prefs.contains("url"))
        }
    }
}
