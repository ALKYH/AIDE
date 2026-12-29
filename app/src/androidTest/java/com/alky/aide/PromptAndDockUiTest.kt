package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class PromptAndDockUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private val context=run.targetContext
    private val id="prompt-fill-"+UUID.randomUUID()
    @After fun cleanup(){ui.mainClock.autoAdvance=true;context.deleteSharedPreferences(id)}

    private fun show(dark:Boolean=false,content:@Composable ()->Unit)=ActivityScenario.launch<Studio>(
        Intent(context,Studio::class.java).setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ).onActivity {host->host.setContent {AideTheme(context.getSharedPreferences(id,0),dark,content)}}

    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("captureSweep")!="yes")return
        ui.waitForIdle()
        android.os.SystemClock.sleep(100)
        val image=run.uiAutomation.takeScreenshot()
        java.io.File(context.getExternalFilesDir(null),"probe-$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG,100,it)
        }
        image.recycle()
    }

    @Test fun rimTapSelectsOnceWhileVerticalDragAndAbandonedDragCancel(){
        var tab by mutableIntStateOf(0)
        var labels by mutableStateOf(true)
        val visits=mutableListOf<Int>()
        show {
            CompositionLocalProvider(LocalDisplay provides LocalDisplay.current.copy(style=VisualStyle.GLASS,navLabels=labels)){
                GlassNavigationLayout(tab,{visits.add(it);tab=it}){
                    Spacer(Modifier.fillMaxSize().padding(bottom=LocalDockInset.current))
                }
            }
        }.use {
            val chat=ui.onNodeWithText("对话")
            val output=ui.onNodeWithText("工作流")
            chat.performTouchInput {click()}
            output.performTouchInput {down(center);moveBy(Offset(width*.23f,-height*.36f));up()}
            chat.performTouchInput {down(center);moveBy(Offset(-width*.8f,0f));moveBy(Offset(0f,-height*1.3f));up()}
            chat.performTouchInput {down(center);moveBy(Offset(-width*.9f,0f));cancel()}
            chat.performTouchInput {down(0,center);down(1,center+Offset(16f,0f));up(1);up(0)}
            ui.runOnIdle {assertTrue(visits.toString(),visits.isEmpty())}
            output.performTouchInput {click(Offset(centerX,2f))}
            ui.runOnIdle {assertEquals(listOf(2),visits)}
            output.performTouchInput {down(center);moveBy(Offset(width*.95f,0f));up()}
            ui.runOnIdle {assertEquals(listOf(2,0),visits);labels=false}
            val settings=ui.onNodeWithContentDescription("设置")
            settings.assertHeightIsAtLeast(48.dp)
            settings.performTouchInput {click(Offset(centerX,height-2f))}
            ui.runOnIdle {assertEquals(listOf(2,0,3),visits)}
        }
    }

    @Test fun quickPromptFillsOnceAndCanBeEditedDuringSweep(){
        var input by mutableStateOf("")
        var sent=0
        val edits=mutableListOf<String>()
        show {
            GlassNavigationLayout(0,{}){
                Column(Modifier.fillMaxSize().padding(horizontal=chatGutter()).padding(bottom=LocalDockInset.current)){
                    ChatPage("",input,{edits.add(it);input=it},{sent++},false,false,"本地",listOf("本地"),{},{},true,null,
                        mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                }
            }
        }.use {
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            ui.onNodeWithText(overviewPrompt).performTouchInput {click()}
            ui.mainClock.advanceTimeBy(105)
            val field=ui.onNodeWithContentDescription("消息")
            field.assertTextContains(overviewPrompt)
            capture("quick")
            ui.runOnUiThread {assertEquals(listOf(overviewPrompt),edits)}
            field.performTextReplacement("换个思路")
            ui.mainClock.advanceTimeBy(700)
            ui.runOnIdle {assertEquals("换个思路",input);assertEquals(0,sent)}
        }
    }

    @Test fun followUpSweepsAcrossWrappedTextAndStops(){
        val text="把刚刚检查的项目配置整理成表格，并标出所有需要升级的依赖和原因"
        val session=CompletionSession {text}
        session.completed("查看配置","已读取")
        var input by mutableStateOf("")
        val fill=PromptFill()
        show(true){
            CompositionLocalProvider(LocalCompletions provides session){
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(22.dp)){
                    Spacer(Modifier.height(140.dp))
                    ComposerSurface(ChatSignal.Idle,null,{Offset.Zero}){
                        ChatDraftField(rememberSpeechDraft(input,{input=it}),"消息","发送消息",5,
                            Modifier.fillMaxWidth().padding(18.dp),fill=fill)
                    }
                }
            }
        }.use {
            ui.mainClock.advanceTimeBy(1100)
            ui.waitForIdle()
            capture("suggestion")
            ui.mainClock.autoAdvance=false
            ui.onNodeWithContentDescription("填入建议",useUnmergedTree=true).performTouchInput {click()}
            ui.mainClock.advanceTimeBy(125)
            ui.runOnUiThread {assertEquals(text,input);assertNotNull(fill.request)}
            val field=ui.onNodeWithContentDescription("消息")
            val during=field.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888,false)
            capture("sweep")
            ui.mainClock.advanceTimeBy(115)
            val later=field.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888,false)
            capture("sweep-late")
            assertFalse("highlight froze between frames",during.sameAs(later))
            ui.mainClock.advanceTimeBy(600)
            val after=field.captureToImage().asAndroidBitmap()
            assertEquals(during.width,after.width)
            assertEquals(during.height,after.height)
            assertFalse("highlight should move",during.sameAs(after))
            // With the cursor unfocused, pixels surrounded by a solid field
            // background cannot acquire any colour from the sweep.
            val pixels=IntArray(after.width*after.height)
            val mask=IntArray(pixels.size)
            after.copy(Bitmap.Config.ARGB_8888,false).also {
                it.getPixels(mask,0,it.width,0,0,it.width,it.height)
                it.recycle()
            }
            // The dominant colour is the field. Thick strokes can have a
            // solid centre too, but those pixels are supposed to change.
            val background=mask.asIterable().groupingBy {it}.eachCount().maxBy {it.value}
            assertTrue(background.value>mask.size/3)
            for(frame in listOf(during,later)){
                val w=frame.width
                frame.getPixels(pixels,0,w,0,0,w,frame.height)
                var leaks=0
                for(i in w+1 until pixels.lastIndex-w){
                    val base=mask[i]
                    if(base==background.key && pixels[i]!=base && mask[i-1]==base && mask[i+1]==base &&
                        mask[i-w]==base && mask[i+w]==base)leaks++
                }
                assertEquals("tint escaped glyphs",0,leaks)
                frame.recycle()
            }
            capture("filled")
            ui.runOnIdle {assertEquals(text,input);assertNull(fill.request)}
            ui.onNodeWithContentDescription("填入建议").assertDoesNotExist()
        }
    }

    @Test fun tappingInlineTextPreservesPrefixAndInsertButtonOnlyHighlightsTheSuffix(){
        val typed="检查依赖"
        val suffix="并列出需要更新的版本"
        val session=CompletionSession {typed+suffix}
        val fill=PromptFill()
        var input by mutableStateOf(typed)
        show {
            CompositionLocalProvider(LocalCompletions provides session){
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(22.dp)){
                    Spacer(Modifier.height(100.dp))
                    ChatDraftField(rememberSpeechDraft(input,{input=it}),"消息","发送消息",4,
                        Modifier.fillMaxWidth(),fill=fill)
                }
            }
        }.use {
            val field=ui.onNodeWithContentDescription("消息")
            field.performClick()
            ui.mainClock.advanceTimeBy(1400)
            ui.waitForIdle()
            val layouts=mutableListOf<TextLayoutResult>()
            field.performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(layouts)}
            val layout=layouts.single()
            assertEquals(typed+suffix,layout.layoutInput.text.text)
            ui.mainClock.autoAdvance=false
            field.performTouchInput {click(layout.getBoundingBox(typed.length+1).center)}
            ui.mainClock.advanceTimeBy(950)
            ui.runOnUiThread {assertEquals(typed,input);assertNull(fill.request)}
            ui.onNodeWithContentDescription("填入建议",useUnmergedTree=true).assertDoesNotExist()
            ui.runOnUiThread {session.reset()}
            ui.mainClock.advanceTimeBy(1300)
            ui.onNodeWithContentDescription("填入建议",useUnmergedTree=true).performTouchInput {click()}
            ui.mainClock.advanceTimeBy(112)
            capture("inline")
            ui.runOnUiThread {
                assertEquals(typed+suffix,input)
                assertEquals(typed.length,fill.request?.start)
            }
            field.performTextInput("！")
            ui.mainClock.advanceTimeBy(630)
            ui.runOnIdle {assertNull(fill.request);assertEquals(typed+suffix+"！",input)}
        }
    }
}
