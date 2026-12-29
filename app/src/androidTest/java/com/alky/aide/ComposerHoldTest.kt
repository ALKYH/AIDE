package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ComposerHoldTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val queue=PromptQueue()
    private val target=PromptTarget("","local",ModelEngine.Native,AgentMode.EXECUTE)
    private var running by mutableStateOf(false)
    private var voices=0
    private var sends=0
    private var stops=0

    private fun show(text:String=""):ActivityScenario<Studio>{
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val actions=PromptActions(queue,PendingPrompt(text,target),queue::insert,{})
        val dictate:()->Unit={voices++}
        val stop:()->Unit={stops++}
        return ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity {activity->
            activity.setContent {
                AideTheme(context.getSharedPreferences("test-agent-theme",0),false){
                    CompositionLocalProvider(LocalPromptActions provides actions,LocalChatDictation provides dictate){
                        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),contentAlignment=Alignment.BottomCenter){
                            PromptDock {
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                                    ChatSubmitActions(text,running,null,if(running)stop else null,"发送"){sends++}
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun hold(label:String):SemanticsNodeInteraction{
        val button=ui.onNodeWithContentDescription(label).assertIsDisplayed()
        button.performTouchInput {down(center)}
        ui.mainClock.advanceTimeBy(1050)
        return button
    }

    @Test fun emptyDraftRequiresAFullHoldAndDictatesOnlyOnce(){
        show().use {
            val voice=ui.onNodeWithContentDescription("长按语音输入")
            voice.performTouchInput {click()}
            voice.performTouchInput {down(center);advanceEventTime(100);cancel()}
            ui.mainClock.advanceTimeBy(1050)
            ui.runOnIdle {assertEquals(0,voices)}
            hold("长按语音输入").performTouchInput {up()}
            ui.runOnIdle {
                assertEquals(1,voices)
                assertEquals(0,sends)
                assertFalse(queue.choosing)
                assertTrue(queue.waiting.isEmpty())
            }
        }
    }

    @Test fun dictationDuringReplyLeavesStopIndependent(){
        running=true
        show().use {
            hold("长按语音输入").performTouchInput {up()}
            ui.runOnIdle {
                assertEquals(1,voices)
                assertEquals(0,stops)
                assertEquals(0,sends)
            }
            ui.onNodeWithContentDescription("停止").performTouchInput {click()}
            ui.runOnIdle {assertEquals(1,stops)}
        }
    }

    @Test fun readyDraftCanCancelOrChoosePriorityWithoutDictating(){
        queue.insert(0,PendingPrompt("安装",target))
        show("构建").use {
            val send=hold("发送")
            ui.onNodeWithTag("queue-slot-0").assertIsDisplayed()
            send.performTouchInput {up()}
            ui.runOnIdle {
                assertFalse(queue.choosing)
                assertEquals(listOf("安装"),queue.waiting.map {it.text})
                running=true
            }
            val later=hold("排队发送")
            val button=later.fetchSemanticsNode().layoutInfo.coordinates
            val slot=ui.onNodeWithTag("queue-slot-0").fetchSemanticsNode().layoutInfo.coordinates
            val position=ui.runOnUiThread {
                slot.localToScreen(Offset(slot.size.width/2f,slot.size.height/2f))-button.localToScreen(Offset.Zero)
            }
            later.performTouchInput {moveTo(position);up()}
            ui.runOnIdle {
                assertEquals(listOf("构建","安装"),queue.waiting.map {it.text})
                assertFalse(queue.choosing)
                assertEquals(0,voices)
                assertEquals(0,sends)
                assertEquals(0,stops)
            }
        }
    }
}
