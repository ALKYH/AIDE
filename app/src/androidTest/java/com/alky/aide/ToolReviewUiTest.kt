package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test

class ToolReviewUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val settings=context.getSharedPreferences("tool-review-tests",0)
    private val gate=ToolReviewGate(settings)

    @Before @After fun reset(){settings.edit().clear().commit()}

    private fun history()=ReviewEntry.entries(settings.getString(ReviewEntry.key,"").orEmpty())
    private suspend fun pending():ToolReviewPrompt=withTimeout(5000){
        while(gate.pending==null)delay(20)
        checkNotNull(gate.pending)
    }

    @Test fun approveOneOperationThenRejectTheSameRequest(){
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            scenario.onActivity {activity->
                activity.setContent {AideTheme(settings,false){ToolReviewDialog(gate)}}
            }
            runBlocking {
                for(allow in listOf(true,false)){
                    val request=async(Dispatchers.Main){
                        gate.allow("terminal_command",JSONObject().put("command","echo sample-value"),project="测试项目")
                    }
                    pending()
                    ui.waitUntil(8000){ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithText("echo sample-value",substring=true).assertExists()
                    assertFalse(request.isCompleted)
                    ui.onNodeWithText(if(allow)"仅允许这次" else "拒绝").performClick()
                    assertEquals(allow,withTimeout(4000){request.await()})
                    ui.waitUntil(8000){ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isEmpty()}
                }
            }
        }
        assertEquals(listOf(ReviewOutcome.Rejected,ReviewOutcome.Approved),history().map {it.outcome})
        assertFalse(settings.getString(ReviewEntry.key,"").orEmpty().contains("sample-value"))
    }

    @Test fun changingRulesOrArgumentsInvalidatesOpenPrompts(){
        runBlocking {
            val args=JSONObject().put("path","one.kt")
            val change=async(Dispatchers.Main){gate.allow("write_file",args)}
            val first=pending()
            args.put("path","other.kt")
            first.answer.complete(true)
            assertFalse(withTimeout(3000){change.await()})
            val revoke=async(Dispatchers.Main){gate.allow("write_file",args)}
            val second=pending()
            settings.edit().putString(ToolReviewPolicy.key,ToolReviewPolicy(ReviewMode.ReadOnly).encode()).apply()
            second.answer.complete(true)
            assertFalse(withTimeout(3000){revoke.await()})
            assertFalse(withTimeout(3000){gate.allow("write_file",args)})
            assertNull(gate.pending)
            assertEquals(List(3){ReviewOutcome.Blocked},history().map {it.outcome})
        }
    }

    @Test fun cancellingARequestCannotApproveTheNextTool(){
        runBlocking {
            val first=async(Dispatchers.Main){gate.allow("install_apk",JSONObject())}
            val cancelled=pending()
            val second=async(Dispatchers.Main){gate.allow("sandbox_open",JSONObject())}
            first.cancelAndJoin()
            val current=pending()
            assertNotSame(cancelled,current)
            assertFalse(cancelled.answer.complete(true))
            assertFalse(second.isCompleted)
            current.answer.complete(false)
            assertFalse(withTimeout(3000){second.await()})
            assertNull(gate.pending)
            assertEquals(listOf(ReviewOutcome.Rejected,ReviewOutcome.Cancelled),history().map {it.outcome})
        }
    }
}
