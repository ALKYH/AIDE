package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SourceEditorInteractionTest {
    @get:Rule val ui=createEmptyComposeRule()

    private fun show(content:@Composable ColumnScope.()->Unit):ActivityScenario<Studio>{
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        return ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity {activity->
            activity.setContent {
                AideTheme(context.getSharedPreferences("test-editor-theme",0),false){
                    Column(Modifier.fillMaxSize().safeDrawingPadding(),content=content)
                }
            }
        }
    }

    @Test fun indentAndAskKeepTheSelectedLinesAcrossFileSwitches(){
        val prefix="fun run() {\n"
        val lines="one()\ntwo()\n"
        val indented="    one()\n    two()\n"
        val expected=TextRange(prefix.length,prefix.length+indented.length)
        var source by mutableStateOf(prefix+lines+"}")
        var other by mutableStateOf(false)
        val mainViewport=EditorViewport()
        val otherViewport=EditorViewport()
        var asked:TextRange?=null
        var command:String?=null
        lateinit var clearFocus:()->Unit
        show {
            val focus=LocalFocusManager.current
            clearFocus={focus.clearFocus()}
            SourceEditor(if(other)"Other.kt" else "Main.kt",if(other)"val x = 1" else source,
                change={source=it},font=14,showLines=true,indent=4,
                ask={start,end->asked=TextRange(start,end)},
                viewport=if(other)otherViewport else mainViewport,command={command=it})
        }.use {
            val editor=ui.onNodeWithContentDescription("源码编辑器")
            editor.performClick()
            editor.performTextInputSelection(TextRange(prefix.length,prefix.length+lines.length))
            ui.onNodeWithContentDescription("增加缩进").performClick()
            ui.runOnIdle {
                assertEquals(prefix+indented+"}",source)
                clearFocus()
            }
            ui.runOnIdle {
                assertEquals(expected,mainViewport.selection)
                other=true
            }
            ui.onNodeWithText("Other.kt").assertIsDisplayed()
            editor.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange,TextRange.Zero))
            ui.onNodeWithContentDescription("问助手").assertDoesNotExist()
            ui.runOnIdle {other=false}
            ui.onNodeWithText("Main.kt").assertIsDisplayed()
            editor.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange,expected))
            ui.onNodeWithContentDescription("问助手").performClick()
            ui.runOnIdle {assertEquals(expected,asked)}
            ui.onNodeWithText("Ln 2   Col 1").performClick()
            ui.runOnIdle {assertEquals("跳至行",command)}
        }
    }

    @Test fun keyboardIndentOutdentAndSavePreserveSource(){
        val original="a()\nb()"
        var source by mutableStateOf(original)
        var command:String?=null
        show {
            SourceEditor("Keys.kt",source,{source=it},font=14,showLines=true,indent=2,command={command=it})
        }.use {
            val editor=ui.onNodeWithContentDescription("源码编辑器")
            editor.performClick()
            editor.performTextInputSelection(TextRange(0,original.length))
            editor.performKeyInput {pressKey(Key.Tab)}
            ui.runOnIdle {assertEquals("  a()\n  b()",source)}
            editor.performKeyInput {keyDown(Key.ShiftLeft);pressKey(Key.Tab);keyUp(Key.ShiftLeft)}
            ui.runOnIdle {assertEquals(original,source)}
            editor.performKeyInput {keyDown(Key.CtrlLeft);pressKey(Key.S);keyUp(Key.CtrlLeft)}
            ui.runOnIdle {
                assertEquals("保存文件",command)
                assertEquals(original,source)
            }
        }
    }
}
