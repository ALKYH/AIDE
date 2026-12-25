package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class InlineCodeUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private var source by mutableStateOf("")
    private var enabled by mutableStateOf(true)
    private val viewport=EditorViewport()
    private val edits=EditHistory()
    private val editor get()=ui.onNodeWithContentDescription("源码编辑器")

    @OptIn(ExperimentalComposeUiApi::class)
    private fun show(completion:InlineCodeSource):ActivityScenario<Studio>{
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        return ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity {activity->
            activity.setContent {
                AideTheme(context.getSharedPreferences("inline-test",0),false){
                    // Inject committed text through Compose semantics. A real IME can
                    // re-open composition on identifiers and suppress the preview.
                    InterceptPlatformTextInput({_,_->awaitCancellation()}){
                        Column(Modifier.fillMaxSize().safeDrawingPadding()){
                            SourceEditor("Math.kt",source,{edits.record(source,it);source=it},14,true,4,
                                viewport=viewport,completion=completion.takeIf {enabled})
                        }
                    }
                }
            }
        }
    }

    private fun waitFor(label:String){
        ui.waitUntil(5000){ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}
    }

    @Test fun lineThenSwipeAndUndoDoNotCommitUnacceptedText(){
        var requests=0
        show(InlineCodeSource {_,_,_->requests++;" 2\nval y = 3"}).use {
            editor.performClick()
            editor.performTextInput("val x =")
            waitFor("一行")
            ui.runOnIdle {assertEquals("val x =",source)}
            ui.onNodeWithText("一行").performClick()
            ui.runOnIdle {assertEquals("val x = 2\n",source)}
            ui.onNodeWithContentDescription("补全操作，右滑接受，左滑忽略").performTouchInput {swipeRight()}
            ui.runOnIdle {
                assertEquals(1,requests)
                assertEquals("val x = 2\nval y = 3",source)
                assertEquals(TextRange(source.length),viewport.selection)
                assertEquals("val x = 2\n",edits.undo(source))
            }
        }
    }

    @Test fun leftFlickOnTextRejectsAndTabAcceptsInFrontOfExistingSuffix(){
        source="foo()"
        val requests=mutableListOf<Pair<String,Int>>()
        show(InlineCodeSource {text,at,_->requests+=text to at;"argument"}).use {
            editor.performClick()
            editor.performTextInputSelection(TextRange(4))
            editor.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange,TextRange(4)))
            editor.performTextInput("x")
            ui.runOnIdle {assertEquals("foo(x)",source);assertEquals(TextRange(5),viewport.selection)}
            waitFor("接受")
            ui.runOnIdle {assertEquals("foo(x)" to 5,requests.single())}
            editor.performTouchInput {
                swipe(Offset(width*.78f,12f),Offset(width*.18f,12f),180)
            }
            ui.onNodeWithText("接受").assertDoesNotExist()
            ui.runOnIdle {assertEquals("foo(x)",source)}
            editor.performTextInputSelection(TextRange(5))
            editor.performTextInput("y")
            waitFor("接受")
            ui.runOnIdle {assertEquals("foo(xy)" to 6,requests.last())}
            editor.performKeyInput {pressKey(Key.Tab)}
            ui.runOnIdle {
                assertEquals("foo(xyargument)",source)
                assertEquals(TextRange(source.length-1),viewport.selection)
            }
        }
    }

    @Test fun selectingRealTextDiscardsThePreviewAndStillSupportsIndent(){
        show(InlineCodeSource {_,_,_->" 123"}).use {
            editor.performClick()
            editor.performTextInput("val x =")
            waitFor("接受")
            editor.performTextInputSelection(TextRange(0,3))
            ui.onNodeWithText("接受").assertDoesNotExist()
            editor.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange,TextRange(0,3)))
            ui.onNodeWithContentDescription("增加缩进").performClick()
            ui.runOnIdle {assertEquals("    val x =",source)}
        }
    }

    @Test fun changingPermissionCancelsTheInFlightStream(){
        var cancelled=false
        show(InlineCodeSource {_,_,preview->
            preview(" result")
            try{awaitCancellation()}finally{cancelled=true}
        }).use {
            editor.performClick()
            editor.performTextInput("return ")
            waitFor("接受")
            ui.runOnIdle {enabled=false}
            ui.onNodeWithText("接受").assertDoesNotExist()
            ui.runOnIdle {assertTrue(cancelled);assertEquals("return ",source)}
        }
    }
}
