package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as Pixel
import android.widget.TextView
import androidx.activity.compose.setContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.noties.markwon.ext.tables.TableRowSpan
import org.junit.*
import org.junit.Assert.*

class ChatAppearanceUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private val context=run.targetContext
    private val id="appearance-"+java.util.UUID.randomUUID()
    private val prefs=context.getSharedPreferences(id,0)
    private var dark by mutableStateOf(true)
    @After fun cleanup(){ui.mainClock.autoAdvance=true;context.deleteSharedPreferences(id)}

    private fun show(content:@Composable ()->Unit)=ActivityScenario.launch<Studio>(
        Intent(context,Studio::class.java).setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ).onActivity {host->host.setContent {
        // setContent replaces Studio's theme and its system bar side effect.
        val night=dark
        SideEffect {
            androidx.core.view.WindowCompat.getInsetsController(host.window,host.window.decorView).apply {
                isAppearanceLightStatusBars=!night
                isAppearanceLightNavigationBars=!night
            }
        }
        AideTheme(prefs,night){content()}
    }}
    private fun view(scene:ActivityScenario<Studio>,phrase:String):TextView {
        var result:TextView?=null
        ui.waitUntil(6000){
            scene.onActivity {activity->
                result=(activity.window.decorView as android.view.ViewGroup).descendants.filterIsInstance<TextView>()
                    .firstOrNull {it.layout!=null && it.width>0 && phrase in it.text}
            }
            result!=null
        }
        return checkNotNull(result)
    }
    private fun frame(name:String){
        if(InstrumentationRegistry.getArguments().getString("captureAppearance")!="yes")return
        ui.waitForIdle()
        run.waitForIdleSync()
        android.os.SystemClock.sleep(380)
        val image=run.uiAutomation.takeScreenshot()
        context.openFileOutput("theme-$name.png",0).use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
        image.recycle()
    }
    @Test fun markdownCellInkSurvivesFirstLayoutAndThemeChanges(){
        val content="## 构建报告\n\n已检查 **应用模块**，目标为 `debug`。查看 [配置文档](https://developer.android.com)。\n\n"+
            "> 提交之前，请核对版本号和签名。\n\n~~~kotlin\nval variant = \"debug\"\n~~~\n\n"+
            "| 模块 | 结果 |\n| --- | --- |\n| app | 构建通过 |\n| shared | 测试通过 |\n\n"+
            "- [x] 编译应用\n- [ ] 安装到设备"
        show {
            GlassNavigationLayout(0,{}){
                Column(Modifier.fillMaxSize().padding(horizontal=chatGutter()).padding(top=6.dp,bottom=LocalDockInset.current)){
                    ChatPage("你 · 检查构建结果\n\n助手 · "+content,"",{},{},false,false,"本地",listOf("本地"),{},{},true,null,
                        mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                }
            }
        }.use {scene->
            val text=view(scene,"构建报告")
            fun checkInk(name:String){
                ui.waitForIdle()
                frame(name)
                ui.runOnUiThread {
                    val value=text.text as android.text.Spanned
                    val rows=value.getSpans(0,value.length,TableRowSpan::class.java)
                    assertEquals(3,rows.size)
                    val bitmap=Bitmap.createBitmap(text.width,text.height,Bitmap.Config.ARGB_8888)
                    val canvas=Canvas(bitmap)
                    canvas.drawColor(if(dark)Pixel.rgb(17,24,20) else Pixel.WHITE)
                    text.draw(canvas)
                    val layout=text.layout
                    for(row in rows){
                        val line=layout.getLineForOffset(value.getSpanStart(row))
                        val pad=with(ui.density){4.dp.roundToPx()}
                        var high=0
                        var low=255
                        for(y in layout.getLineTop(line)+pad until layout.getLineBottom(line)-pad){
                            for(x in pad until text.width/2-pad){
                                val g=Pixel.green(bitmap.getPixel(x,y))
                                low=minOf(low,g);high=maxOf(high,g)
                            }
                        }
                        android.util.Log.i("AideThemeTest","$name, ink $low..$high")
                        assertTrue("$name ink $low..$high",if(dark)high>150 else low<115)
                    }
                    bitmap.recycle()
                }
            }
            checkInk("dark")
            ui.runOnIdle {dark=false}
            ui.waitUntil(4000){ui.runOnUiThread {Pixel.green(text.currentTextColor)<115}}
            checkInk("light")
            ui.runOnIdle {dark=true}
            ui.waitUntil(4000){ui.runOnUiThread {Pixel.green(text.currentTextColor)>150}}
            checkInk("dark-return")
        }
    }

    @Test fun returnToLongFinishedReplyStartsAtEnd()=checkTail(false)
    @Test fun returnToBufferedReplyStartsAtEnd()=checkTail(true)

    private fun checkTail(streaming:Boolean){
        val reveal=ReplyReveal("first",0,true).apply {claimed=true}
        val timeline=ChatTimeline(prefs)
        val actions=TimelineActions(timeline,false,{},null,"",{},{emptyList()},{_,_->},null,{})
        var visible by mutableStateOf(false)
        val body=(1..180).joinToString("\n\n"){"构建记录 $it，版本一致。"}
        if(streaming)reveal.partial.value=body
        val content=if(streaming)"" else "助手 · "+body
        show {
            val holder=rememberSaveableStateHolder()
            if(visible)holder.SaveableStateProvider("same"){
                CompositionLocalProvider(LocalReplyReveal provides reveal,LocalTimeline provides actions){
                    Conversation(content,modifier=Modifier.fillMaxSize().safeDrawingPadding())
                }
            }
        }.use {scene->
            ui.mainClock.autoAdvance=false
            ui.runOnIdle {visible=true}
            repeat(30){
                ui.mainClock.advanceTimeByFrame()
                android.os.SystemClock.sleep(10)
                ui.waitForIdle()
                var measured=false
                scene.onActivity {activity->
                    measured=(activity.window.decorView as android.view.ViewGroup).descendants.filterIsInstance<TextView>()
                        .any {it.height>0 && it.text.contains("构建记录 180")}
                }
                if(measured){
                    val text=view(scene,"构建记录 180")
                    ui.mainClock.advanceTimeBy(64)
                    ui.waitForIdle()
                    ui.runOnUiThread {
                        val xy=IntArray(2)
                        text.getLocationInWindow(xy)
                        val over=xy[1]+text.height-text.rootView.height
                        android.util.Log.i("AideThemeTest","tail overflow $over px")
                        assertTrue("overflow $over px",over<16)
                    }
                    return@use
                }
            }
            fail("The long reply was not measured")
        }
    }

    @Test fun returnWhileReadingKeepsPosition(){
        var visible by mutableStateOf(true)
        val content="助手 · "+(1..70).joinToString("\n\n"){"构建记录 $it，版本一致。"}
        show {
            val holder=rememberSaveableStateHolder()
            if(visible)holder.SaveableStateProvider("chat"){
                Conversation(content,modifier=Modifier.fillMaxSize().safeDrawingPadding())
            }
        }.use {scene->
            fun offset():Int{
                val text=view(scene,"构建记录 70")
                ui.waitForIdle()
                return ui.runOnUiThread {IntArray(2).also {text.getLocationInWindow(it)}[1]}
            }
            val end=offset()
            ui.onNode(hasScrollAction()).performTouchInput {swipeDown(durationMillis=600)}
            ui.onNodeWithContentDescription("回到底部").assertExists()
            val reading=offset()
            assertTrue("swipe was ignored",reading>end+60)
            ui.runOnIdle {visible=false}
            ui.waitForIdle()
            ui.runOnIdle {visible=true}
            val restored=offset()
            assertEquals("return to reading",reading.toFloat(),restored.toFloat(),2f)
        }
    }

    @Test fun idleChatIsReusedOnQuickReturnAndReleasedWhenBusy(){
        var tab by mutableIntStateOf(0)
        var idle by mutableStateOf(true)
        var mounted=0
        var released=0
        show {
            MainPage(tab,3,true,chatTarget=0,keepIdleChat=idle){page->
                if(page==0){
                    DisposableEffect(Unit){mounted++;onDispose {released++}}
                    Column(Modifier.fillMaxSize().safeDrawingPadding()){
                        ChatPage("助手 · 保留这段历史","",{},{},false,false,"本地",listOf("本地"),{},{},true,null,
                            mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                    }
                }else androidx.compose.material3.Text("其他页面")
            }
        }.use {scene->
            val original=view(scene,"保留这段历史")
            ui.runOnIdle {tab=1}
            ui.onNodeWithText("其他页面").assertIsDisplayed()
            ui.onNodeWithContentDescription("消息").assertDoesNotExist()
            ui.runOnIdle {tab=0}
            ui.onNodeWithContentDescription("消息").assertIsDisplayed()
            assertSame(original,view(scene,"保留这段历史"))
            ui.runOnIdle {assertEquals(1,mounted);tab=3}
            ui.runOnIdle {idle=false}
            ui.runOnIdle {assertEquals(1,released);idle=true}
            ui.runOnIdle {assertEquals(1,mounted);tab=0}
            ui.onNodeWithContentDescription("消息").assertIsDisplayed()
            ui.runOnIdle {assertEquals(2,mounted)}
        }
    }

    @Test fun veryWideTablesAndLongMixedMarkdownStayReadable(){
        val header=(1..52).joinToString("|",prefix="|",postfix="|"){"col$it"}
        val line="|"+("---|".repeat(52))
        val wide="宽表校验\n\n$header\n$line\n$header"
        val long=(1..128).joinToString("\n\n"){"### 段落$it\n\n**任务** `value$it`\n\n| 列 | 值 |\n| --- | --- |\n| 记录 | $it |"}
        var body by mutableStateOf(wide)
        show {
            Column(Modifier.fillMaxWidth().safeDrawingPadding()){
                AssistantReply(body,rememberChatMarkdown())
            }
        }.use {scene->
            assertTrue(view(scene,"宽表校验").text.contains("col52"))
            ui.runOnIdle {body=long}
            val content=view(scene,"段落128").text as android.text.Spanned
            assertEquals(256,content.getSpans(0,content.length,TableRowSpan::class.java).size)
        }
    }

    @Test fun markdownRowsCanBeReusedAfterRapidDirectionChanges(){
        show {
            val markdown=rememberChatMarkdown()
            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().safeDrawingPadding()){
                items(80){index->
                    Box(Modifier.fillMaxWidth().height(170.dp)){
                        AssistantReply("**模块 [$index]**\n\n| 模块 | 状态 |\n| --- | --- |\n| app | 完成 |",markdown)
                    }
                }
            }
        }.use {scene->
            for(index in listOf(0,42,9,58,0)){
                ui.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
                val text=view(scene,"模块 [$index]")
                ui.runOnIdle {
                    val value=text.text as android.text.Spanned
                    assertEquals(2,value.getSpans(0,value.length,TableRowSpan::class.java).size)
                    assertFalse(text.hasSelection())
                }
            }
        }
    }

    @Test fun slashSearchReplacesActionsAndAttachesOnlyTheChosenFile(){
        var query by mutableStateOf("/tes")
        val chosen=mutableListOf<String>()
        val controls=ChatControls(emptyList(),{},{chosen+=it},null,"",{(1..50).map {"src/File$it.kt"}},
            false,false,false,"",emptyList(),null,null,null,{},{emptyList()},emptyList(),null,{},null,
            emptyList(),{},{},false)
        show {
            Column(Modifier.fillMaxSize().safeDrawingPadding()){
                ChatActionSuggestions(controls,query,{query=it},240.dp)
            }
        }.use {
            ui.runOnIdle {query="/项目文件"}
            ui.onNodeWithText("项目文件").performClick()
            ui.waitUntil(5000){ui.onAllNodesWithText("src/File1.kt").fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(hasSetTextAction()).performTextInput("File42")
            ui.onNodeWithText("src/File1.kt").assertDoesNotExist()
            ui.onNodeWithText("src/File42.kt").performClick()
            ui.runOnIdle {
                assertEquals(listOf("src/File42.kt"),chosen)
                assertEquals("",query)
            }
        }
    }

    @Test fun reservedDockCapturesLivePageOnlyForOverlayOrScrollingTab(){
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT>=31)
        var tab by mutableIntStateOf(0)
        var panel by mutableStateOf(false)
        lateinit var shared:GlassScene
        show {
            val scene=checkNotNull(LocalGlassScene.current)
            SideEffect {shared=scene}
            Box(Modifier.fillMaxSize()){
                GlassNavigationLayout(tab,{tab=it},dockOverBackground=tab==0 || tab==1,
                    pageBackground=Modifier.drawBehind {drawRect(Color.DarkGray)}){
                    Spacer(Modifier.fillMaxSize().padding(bottom=LocalDockInset.current).drawBehind {drawRect(Color.Red)})
                }
                if(panel)Spacer(Modifier.size(88.dp).frostedOverlay(androidx.compose.ui.graphics.RectangleShape))
            }
        }.use {
            ui.runOnIdle {assertNull(shared.layer);panel=true}
            ui.waitUntil(3000){shared.layer!=null && shared.floatingSurfaces==1}
            ui.runOnIdle {panel=false;tab=1}
            ui.waitUntil(3000){shared.layer==null && shared.floatingSurfaces==0}
            ui.runOnIdle {tab=3}
            ui.waitUntil(3000){shared.layer!=null}
            ui.runOnIdle {tab=0}
            ui.waitUntil(3000){shared.layer==null}
        }
    }

    @Test fun holdingTabHasNoFlashAndDraggingStillSelects(){
        var tab by mutableIntStateOf(0)
        var style by mutableStateOf(VisualStyle.GLASS)
        show {
            CompositionLocalProvider(LocalDisplay provides LocalDisplay.current.copy(style=style,navLabels=true)){
                GlassNavigationLayout(tab,{tab=it}){
                    Spacer(Modifier.fillMaxSize().drawBehind {
                        val pitch=22.dp.toPx()
                        for(i in 0..(size.width/pitch).toInt()){
                            drawRect(if(i%2==0)Color.White else Color.Black,Offset(i*pitch,0f),Size(pitch,size.height))
                        }
                    })
                }
            }
        }.use {
            for(current in VisualStyle.entries){
                ui.runOnIdle {style=current;tab=0}
                ui.waitForIdle()
                val target=ui.onNodeWithText("设置")
                val chat=ui.onNodeWithText("对话")
                if(current==VisualStyle.GLASS)frame("glass")
                fun snapshot()=target.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888,false)
                val before=snapshot()
                target.performTouchInput {down(center)}
                ui.mainClock.advanceTimeBy(140)
                val held=snapshot()
                target.performTouchInput {up()}
                ui.waitForIdle()
                assertTrue("$current changed while held",before.sameAs(held))
                assertEquals(3,tab)
                before.recycle();held.recycle()
                if(current==VisualStyle.GLASS){
                    val dx=chat.fetchSemanticsNode().boundsInRoot.center.x-target.fetchSemanticsNode().boundsInRoot.center.x
                    target.performTouchInput {down(center);moveBy(Offset(dx*.53f,0f))}
                    ui.mainClock.advanceTimeBy(48)
                    frame("drag")
                    target.performTouchInput {moveBy(Offset(dx*.47f,0f));up()}
                    ui.waitForIdle()
                    assertEquals(0,tab)
                }
            }
        }
    }
}
