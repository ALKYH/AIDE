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

    @Test fun conversationApprovalCanBeReusedOnlyForThatToolAndRevoked(){
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            scenario.onActivity {activity->
                activity.setContent {AideTheme(settings,false){ToolReviewDialog(gate)}}
            }
            runBlocking {
                val grants=ConversationGrants()
                suspend fun write(path:String)=gate.allow("write_file",JSONObject().put("path",path),grants=grants)
                val request=async(Dispatchers.Main){write("one.kt")}
                assertTrue(pending().canRemember)
                ui.waitUntil(8000){ui.onAllNodesWithText("本对话内始终允许").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithText("本对话内始终允许").performClick()
                assertTrue(withTimeout(4000){request.await()})
                assertTrue(withTimeout(3000){write("two.kt")})
                assertEquals(List(2){ReviewOutcome.Conversation},history().map {it.outcome})
                assertFalse(withTimeout(3000){write("../blocked.kt")})
                suspend fun reject(eligible:Boolean,call:suspend ()->Boolean){
                    val job=async(Dispatchers.Main){call()}
                    val prompt=pending()
                    assertEquals(eligible,prompt.canRemember)
                    prompt.answer.complete(ReviewChoice.Reject)
                    assertFalse(withTimeout(3000){job.await()})
                }
                reject(false){write(".env")}
                reject(true){gate.allow("replace_at",JSONObject().put("path","a.kt"),grants=grants)}
                reject(true){gate.allow("write_file",JSONObject().put("path","a.kt"),grants=ConversationGrants())}
                reject(false){gate.allow("terminal_command",JSONObject().put("command","pwd"))}
                ui.runOnUiThread {grants.clear()}
                reject(true){write("three.kt")}
                val waiting=async(Dispatchers.Main){write("four.kt")}
                val prompt=pending()
                ui.runOnUiThread {grants.close()}
                prompt.answer.complete(ReviewChoice.Conversation)
                assertFalse(withTimeout(3000){waiting.await()})
                assertFalse(write("five.kt"))
            }
        }
    }

    @Test fun changingRulesOrArgumentsInvalidatesOpenPrompts(){
        runBlocking {
            val args=JSONObject().put("path","one.kt")
            val change=async(Dispatchers.Main){gate.allow("write_file",args)}
            val first=pending()
            args.put("path","other.kt")
            first.answer.complete(ReviewChoice.Once)
            assertFalse(withTimeout(3000){change.await()})
            val revoke=async(Dispatchers.Main){gate.allow("write_file",args)}
            val second=pending()
            settings.edit().putString(ToolReviewPolicy.key,ToolReviewPolicy(ReviewMode.ReadOnly).encode()).apply()
            second.answer.complete(ReviewChoice.Once)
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
            assertFalse(cancelled.answer.complete(ReviewChoice.Once))
            assertFalse(second.isCompleted)
            current.answer.complete(ReviewChoice.Reject)
            assertFalse(withTimeout(3000){second.await()})
            assertNull(gate.pending)
            assertEquals(listOf(ReviewOutcome.Rejected,ReviewOutcome.Cancelled),history().map {it.outcome})
        }
    }
}
