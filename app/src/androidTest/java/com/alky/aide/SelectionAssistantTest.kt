package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SelectionAssistantTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val original="val one = 1\nval keep = 2\nval two = 3\n"
    private val proposed="val one = 11\n// note\nval keep = 2\nval two = 33\n"
    private var source by mutableStateOf(original)
    private var disk=original
    private val viewport=EditorViewport()
    private val writes=mutableListOf<String>()
    private var prompt=""
    private var followUp=""
    private var gate:CompletableDeferred<Unit>?=null

    private fun open():ActivityScenario<Studio>{
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val engine=object:TurnEngine{
            override suspend fun next(history:JSONArray,allowed:Set<String>,onText:((String)->Unit)?):JSONObject {
                check(allowed.isEmpty())
                val payload=JSONObject(history.getJSONObject(1).getString("content"))
                prompt=payload.getString("request")
                gate?.await()
                if(onText!=null){
                    onText("简短")
                    return msg("assistant","简短解释")
                }
                return msg("assistant",JSONObject().put("replacement",proposed).toString())
            }
        }
        return ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity {activity->
            activity.setContent {
                AideTheme(context.getSharedPreferences("test-editor-theme",0),false){
                    Column(Modifier.fillMaxSize().safeDrawingPadding()){
                        val range=viewport.selection
                        AssistedEditor("Test.kt",source,source!=disk,viewport,
                            if(range.collapsed)null else range.min until range.max,14,
                            active=true,busy=false,readable=true,writable=true,model="fixture",
                            modelForm={},client={engine},permitted={true},readDisk={disk},
                            apply={before,after->
                                check(source==before)
                                writes+=after
                                source=after
                                true
                            },followUp={target,answer->followUp=target.code+answer}
                        ){bar->
                            SourceEditor("Test.kt",source,{source=it},14,true,4,viewport=viewport,selectionBar=bar)
                        }
                    }
                }
            }
        }
    }

    private fun select(){
        val editor=ui.onNodeWithContentDescription("源码编辑器")
        editor.performClick()
        editor.performTextInputSelection(TextRange(0,source.length))
    }
    private fun waitFor(text:String){
        ui.waitUntil(7000){ui.onAllNodesWithText(text,substring=true).fetchSemanticsNodes().isNotEmpty()}
    }

    @Test fun editInstructionThenAcceptOnlyOneHunk(){
        open().use {
            select()
            ui.onNodeWithText("修改").performClick()
            ui.onNodeWithContentDescription("描述如何修改选区").performTextInput("change constants")
            ui.onNodeWithContentDescription("生成修改").performClick()
            waitFor("第 1 / 2 处")
            ui.runOnIdle {assertTrue(writes.isEmpty());assertEquals("change constants",prompt)}
            waitFor("等待确认")
            ui.onNodeWithText("接受").performClick()
            waitFor("已接受 1 · 已拒绝 0")
            ui.onNodeWithText("拒绝").performClick()
            ui.onNodeWithContentDescription("源码编辑器").assertIsDisplayed()
            ui.runOnIdle {
                assertEquals(listOf("val one = 11\n// note\nval keep = 2\nval two = 3\n"),writes)
                assertEquals(writes.single(),source)
                assertEquals(original,disk)
            }
        }
    }

    @Test fun refactorOutOfOrderAndBlockAnExternalConflict(){
        open().use {
            select()
            ui.onNodeWithText("重构").performClick()
            waitFor("等待确认")
            ui.onNodeWithContentDescription("下一处建议").performClick()
            waitFor("第 2 / 2 处")
            ui.onNodeWithText("拒绝").performClick()
            waitFor("已接受 0 · 已拒绝 1")
            ui.runOnIdle {disk="new text"}
            ui.onNodeWithText("接受").performClick()
            waitFor("文件已变化")
            ui.onNodeWithText("返回编辑器").performClick()
            ui.runOnIdle {assertTrue(writes.isEmpty());assertEquals(original,source)}
        }
    }

    @Test fun explainAndFollowUpDoNotEditTheBuffer(){
        open().use {
            select()
            ui.onNodeWithText("解释").performClick()
            waitFor("继续追问")
            ui.onNodeWithText("继续追问").performClick()
            ui.runOnIdle {assertEquals(original+"简短解释",followUp);assertTrue(writes.isEmpty())}
        }
    }

    @Test fun allRemainingIsASingleUndoableBufferChange(){
        open().use {
            select()
            ui.onNodeWithText("重构").performClick()
            waitFor("等待确认")
            ui.onNodeWithContentDescription("更多审阅操作").performClick()
            ui.onNodeWithText("全部接受").performClick()
            ui.onNodeWithContentDescription("源码编辑器").assertIsDisplayed()
            ui.runOnIdle {
                assertEquals(listOf(proposed),writes)
                assertEquals(original,disk)
                assertEquals(TextRange(0,proposed.length),viewport.selection)
            }
        }
    }

    @Test fun aManualEditInvalidatesAnInFlightProposal(){
        gate=CompletableDeferred()
        open().use {
            select()
            ui.onNodeWithText("重构").performClick()
            ui.onNodeWithContentDescription("停止生成").assertIsDisplayed()
            ui.runOnIdle {source="manual change"}
            ui.runOnIdle {gate!!.complete(Unit)}
            ui.onNodeWithText("接受").assertDoesNotExist()
            ui.runOnIdle {assertTrue(writes.isEmpty());assertEquals("manual change",source)}
        }
    }

    @Test fun cancellationDoesNotReopenAReview(){
        gate=CompletableDeferred()
        open().use {
            select()
            ui.onNodeWithText("重构").performClick()
            ui.onNodeWithContentDescription("停止生成").performClick()
            ui.runOnIdle {gate!!.complete(Unit)}
            ui.onNodeWithText("重构").assertIsDisplayed()
            ui.onNodeWithText("接受").assertDoesNotExist()
            ui.runOnIdle {assertTrue(writes.isEmpty())}
        }
    }
}
