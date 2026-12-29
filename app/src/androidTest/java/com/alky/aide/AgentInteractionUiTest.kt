package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.view.descendants
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AgentInteractionUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun show(content: @Composable () -> Unit): ActivityScenario<Studio> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return ActivityScenario.launch<Studio>(Intent(context, Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity { activity ->
            activity.setContent { AideTheme(context.getSharedPreferences("test-agent-theme",0),false) { content() } }
        }
    }

    @Test fun sharedCodeEditorKeepsSelectionAndNavigationOnAndroid() {
        var text by mutableStateOf("fun main() {\n    print(1)\n}")
        var jump by mutableStateOf<SourceIssue?>(null)
        var picked: IntRange? = null
        show {
            androidx.compose.foundation.layout.Column {
                SourceEditor("Main.kt", text, { text = it }, 14, true, 4,
                    jump = jump, selected = { picked = it }, onJumped = { jump = null })
            }
        }.use {
            val editor = ui.onNodeWithContentDescription("源码编辑器")
            editor.assertIsDisplayed().performTextReplacement("val first = 1\nval next = 2")
            ui.runOnIdle {
                assertEquals("val first = 1\nval next = 2", text)
                jump = findInText("Main.kt", text, "next", 1).single()
            }
            ui.waitUntil(5000) { jump == null }
            ui.onNodeWithText("Ln 2   Col 5").assertExists()
            editor.performTextInputSelection(androidx.compose.ui.text.TextRange(18, 22))
            ui.runOnIdle { assertEquals(18 until 22, picked) }
            ui.onNodeWithContentDescription("增加缩进").performClick()
            ui.runOnIdle {
                assertEquals("val first = 1\nval      = 2", text)
                assertNull(picked)
            }
        }
    }

    @Test fun flowShaderCompilesOnSupportedDevices(){
        if(android.os.Build.VERSION.SDK_INT>=33)android.graphics.RuntimeShader(flowShader)
    }

    @Test fun streamingAfterTableKeepsEveryRenderedRowAtItsFinalHeight(){
        val marker=ReplyReveal("tableTail",0,true)
        val table="| 模块 | 详细结果 |\n| --- | --- |\n"+
            "| 构建工具 | 已完成构建和签名并检查多个输出文件，长单元格应该换行 |\n"+
            "| 测试 | 全部通过 |\n\n"
        var body by mutableStateOf(table+"正文0")
        var live by mutableStateOf(true)
        show {Column {AssistantReply(body,rememberChatMarkdown(),marker,streaming=live)}}.use {scenario->
            var target:android.widget.TextView?=null
            ui.waitUntil(6000){
                scenario.onActivity {activity->
                    target=(activity.window.decorView as android.view.ViewGroup).descendants
                        .filterIsInstance<android.widget.TextView>().firstOrNull {it.text.endsWith("正文0") && it.layout!=null}
                }
                target!=null
            }
            ui.waitForIdle()
            val view=checkNotNull(target)
            val tops=mutableListOf<Int>()
            fun top():Int {
                val layout=view.layout
                return layout.getLineTop(layout.getLineForOffset(view.text.indexOf("正文")))
            }
            val before=ui.runOnUiThread {top()}
            val observer=android.view.ViewTreeObserver.OnPreDrawListener {
                if(view.layout!=null && view.text.contains("正文"))tops.add(top())
                true
            }
            ui.runOnUiThread {view.viewTreeObserver.addOnPreDrawListener(observer)}
            try {
                repeat(8){i->
                    val tail="继续追加说明"+i
                    ui.runOnUiThread {body+="\n\n"+tail;if(i==7)live=false}
                    ui.waitUntil(4000){ui.runOnUiThread {view.text.endsWith(tail)}}
                }
                ui.waitForIdle()
                ui.runOnUiThread {
                    assertTrue(tops.size>=8)
                    assertEquals(listOf(before),tops.distinct())
                }
            } finally {ui.runOnUiThread {view.viewTreeObserver.removeOnPreDrawListener(observer)}}
        }
    }

    @Test fun streamingMarkdownHoldsSpaceUntilFinalLayout(){
        val marker=ReplyReveal("table",0,true)
        var body by mutableStateOf("未完成的表格\n\n"+"| 模块 | 检查结果 |\n".repeat(12))
        var streaming by mutableStateOf(true)
        val height=java.util.concurrent.atomic.AtomicInteger()
        show {
            Column(Modifier.fillMaxSize()){
                Box(Modifier.fillMaxWidth().onSizeChanged {height.set(it.height)}){
                    AssistantReply(body,rememberChatMarkdown(),marker,streaming=streaming)
                }
            }
        }.use {
            ui.waitUntil(5000){height.get()>0}
            ui.waitForIdle()
            val previous=height.get()
            ui.runOnIdle {body="| 模块 | 状态 |\n| --- | --- |\n| AIDE | 已完成 |"}
            ui.waitForIdle()
            android.os.SystemClock.sleep(400)
            ui.waitForIdle()
            assertTrue(height.get()>=previous)
            ui.runOnIdle {streaming=false}
            ui.waitUntil(5000){height.get() in 1 until previous}
        }
    }

    @Test fun composerLightKeepsItsPositionWhenStatusChanges(){
        var signal by mutableStateOf(ChatSignal.Idle)
        show {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)){
                Box(Modifier.fillMaxWidth().testTag("composer-light")){
                    ComposerSurface(signal,null,{androidx.compose.ui.geometry.Offset.Zero}){Spacer(Modifier.height(96.dp))}
                }
            }
        }.use {
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            try {
                fun sample(ms:Long):IntArray{
                    ui.mainClock.advanceTimeBy(ms)
                    val bitmap=ui.onNodeWithTag("composer-light").captureToImage().asAndroidBitmap()
                    // Sample the moving pools away from the border and text.
                    return IntArray(9){i->bitmap.getPixel(bitmap.width*(i%3+1)/4,bitmap.height*(i/3+1)/4)}
                }
                fun distance(a:IntArray,b:IntArray)=a.indices.sumOf {i->
                    listOf(0,8,16).sumOf {shift->kotlin.math.abs(((a[i] shr shift) and 255)-((b[i] shr shift) and 255))}
                }
                ui.runOnUiThread {signal=ChatSignal.Running}
                val green=sample(1800)
                ui.runOnUiThread {signal=ChatSignal.Failed}
                val first=sample(64)
                val red=sample(900)
                ui.runOnUiThread {signal=ChatSignal.Done}
                val blue=sample(900)
                assertTrue(distance(green,first)<distance(green,red))
                assertTrue(distance(red,blue)>30)
                ui.runOnUiThread {signal=ChatSignal.Idle}
                sample(650)
            }finally{ui.mainClock.autoAdvance=true}
        }
    }

    @Test fun generatorOpensConversationOnceWithoutSavingOrRunning(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val id=java.util.UUID.randomUUID().toString()
        val ws=Workspace(context,id)
        var requested by mutableStateOf(true)
        var opened=0
        try {
            show {
                ToolchainPage(ws,false,"android",{},{error("must not execute")},null,{},design={base->
                    check(base==null)
                    opened++
                },generatorRequested=requested,consumeGenerator={requested=false}){picker->picker()}
            }.use {
                ui.runOnIdle {assertFalse(requested);assertEquals(1,opened)}
                ui.onNodeWithText("生成草案").assertDoesNotExist()
                assertFalse(ws.preferences.contains("scheme.selection"))
                assertFalse(ws.preferences.contains("scheme.catalog"))
            }
        } finally {
            ws.root.deleteRecursively()
            privateProjectDir(context,id).deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(context).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    @Test fun chatPredictionWaitsForPauseAndNeverSendsAutomatically(){
        var input by mutableStateOf("")
        val requests=mutableListOf<CompletionQuery>()
        val session=CompletionSession {query->
            requests.add(query)
            if(query.prefix.isEmpty())"展示测试结果" else query.prefix+"并检查输出"
        }
        show {
            CompositionLocalProvider(LocalCompletions provides session){
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)){
                    ChatDraftField(rememberSpeechDraft(input,{input=it}),"消息","发送消息",5,Modifier.fillMaxWidth())
                }
            }
        }.use {
            val field=ui.onNodeWithContentDescription("消息")
            field.performClick()
            ui.mainClock.autoAdvance=false
            ui.runOnUiThread{input="执行"}
            ui.mainClock.advanceTimeBy(400)
            ui.runOnUiThread{input="执行测试"}
            ui.mainClock.advanceTimeBy(600)
            ui.runOnUiThread{assertTrue(requests.isEmpty())}
            ui.mainClock.advanceTimeBy(450)
            ui.mainClock.autoAdvance=true
            ui.runOnIdle {
                assertEquals("执行测试",requests.single().prefix)
                assertEquals("执行测试",input)
            }
            field.performKeyInput {pressKey(androidx.compose.ui.input.key.Key.Tab)}
            ui.runOnIdle {
                assertEquals("执行测试并检查输出",input)
                input=""
                session.completed("执行测试","全部通过")
            }
            ui.mainClock.advanceTimeBy(750)
            ui.runOnIdle {
                assertEquals("全部通过",requests.last().turn?.reply)
                assertEquals("",input)
            }
            ui.onNodeWithText("展示测试结果",useUnmergedTree=true).performTouchInput {click()}
            ui.mainClock.advanceTimeBy(1300)
            ui.onNodeWithContentDescription("填入建议").assertDoesNotExist()
            ui.runOnIdle {
                assertEquals("",input)
                assertEquals(2,requests.size)
                session.completed("执行测试","复测通过")
            }
            ui.mainClock.advanceTimeBy(900)
            ui.onNodeWithContentDescription("填入建议",useUnmergedTree=true).performTouchInput {click()}
            ui.runOnIdle {assertEquals("展示测试结果",input)}
        }
    }

    @Test fun tappingInlineChoiceRespondsDirectlyExactlyOnce(){
        val question=AgentQuestion("要使用哪种布局？",listOf("列表","网格"))
        show { QuestionDock(question,custom={},stop=null) }.use {
            ui.onNodeWithText("网格").performClick()
            assertTrue(question.answer.isCompleted)
            ui.onNodeWithText("列表").performClick()
            assertEquals("网格",runBlocking {question.answer.await()})
        }
    }

    @Test fun inlineCustomAnswerDoesNotSelectOrSkip(){
        val question=AgentQuestion("目标版本",listOf("开发版","正式版"))
        var opened=false
        show { QuestionDock(question,custom={opened=true},stop=null) }.use {
            ui.onNodeWithText("自定义回答").performClick()
            assertTrue(opened)
            assertFalse(question.answer.isCompleted)
            ui.onNodeWithText("跳过").performClick()
            assertTrue(question.answer.isCompleted)
            assertNull(runBlocking {question.answer.await()})
        }
    }

    @Test fun checklistUpdatesAndSurvivesTimelineReopen(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val key="task-test-"+java.util.UUID.randomUUID()
        try{
            val store=context.getSharedPreferences(key,0)
            val timeline=ChatTimeline(store)
            var steps by mutableStateOf(listOf("✓ · 读取源码","进行中 · 运行测试","待处理 · 检查报告"))
            show { ChatPlan(steps,live=true) }.use {
                ui.onNodeWithText("1/3").assertIsDisplayed()
                ui.onNodeWithText("任务清单").performClick()
                ui.onNodeWithText("读取源码").assertIsDisplayed()
                ui.runOnIdle {steps=listOf("✓ · 读取源码","✓ · 运行测试","进行中 · 检查报告")}
                ui.onNodeWithText("2/3").assertIsDisplayed()
            }
            timeline.savePlan("alpha",steps)
            assertEquals(steps,ChatTimeline(store).readPlan("alpha"))
            assertTrue(ChatTimeline(store).readPlan("beta").isEmpty())
            timeline.savePlan("alpha",emptyList())
            assertTrue(timeline.readPlan("alpha").isEmpty())
        }finally {context.deleteSharedPreferences(key)}
    }

    @Test fun conversationContrastFollowsScrollAndResizing(){
        val list=LazyListState()
        var height by mutableStateOf(260.dp)
        show {
            Box(Modifier.safeDrawingPadding()){
                LazyColumn(Modifier.width(180.dp).height(height).testTag("edges").background(Color.White)
                    .conversationEdges(list,false),state=list){
                    items(24){Spacer(Modifier.fillMaxWidth().height(60.dp).background(Color.Black))}
                }
            }
        }.use {
            fun checkEdges(first:Boolean,last:Boolean){
                ui.waitForIdle()
                val image=ui.onNodeWithTag("edges").captureToImage().asAndroidBitmap()
                fun lightness(y:Int)=android.graphics.Color.red(image.getPixel(image.width/2,y))
                if(first)assertTrue(lightness(2)<15) else assertTrue(lightness(2)>210)
                if(last)assertTrue(lightness(image.height-3)<15) else assertTrue(lightness(image.height-3)>210)
                assertTrue(lightness(image.height/2)<15)
            }
            checkEdges(true,false)
            ui.runOnIdle {list.requestScrollToItem(5)}
            checkEdges(false,false)
            ui.runOnIdle {height=132.dp}
            checkEdges(false,false)
            ui.runOnIdle {list.requestScrollToItem(23)}
            checkEdges(false,true)
        }
    }

    @Test fun markdownUsesChatScaleAndKeepsBothGutters(){
        val transcript="你 · 检查一下构建结果\n\n助手 · ## 构建检查\n\n**编译通过**，已生成 `app-debug.apk`。\n\n"+
            "- [x] 编译 Kotlin 源码\n- [ ] 在设备上安装\n\n> 先核对目标设备，再运行安装命令。\n\n"+
            "```kotlin\nval build = \"debug\"\n```\n\n| 模块 | 状态 |\n| --- | --- |\n| app | 通过 |"
        show {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()){
                Column(Modifier.safeDrawingPadding().padding(horizontal=chatGutter(),vertical=8.dp),
                    verticalArrangement=Arrangement.spacedBy(8.dp)){
                    ChatPage(transcript,"",{},{},false,false,"Realtime",listOf("Realtime"),{},{},true,null,
                        mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                }
            }
        }.use {scenario->
            var ready=false
            ui.waitUntil(8000){
                scenario.onActivity {activity->
                    val view=(activity.window.decorView as android.view.ViewGroup).descendants.filterIsInstance<android.widget.TextView>()
                        .firstOrNull {it.text.contains("编译通过") && it.width>0}
                    if(view!=null){
                        val xy=IntArray(2)
                        view.getLocationInWindow(xy)
                        val screen=activity.window.decorView.width
                        assertTrue(kotlin.math.abs(xy[0]-(screen-xy[0]-view.width))<=2)
                        assertEquals(with(ui.density){14.sp.toPx()},view.textSize,1f)
                        ready=true
                    }
                }
                ready
            }
            ui.waitForIdle()
            if(InstrumentationRegistry.getArguments().getString("chatCapture")=="1"){
                val bitmap=ui.onRoot().captureToImage().asAndroidBitmap()
                val dir=InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
                java.io.File(dir,"chat-preview.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                }
            }
        }
    }

    @Test fun workspaceButtonShowsRecentToolCardWithPanelTypography(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val key="workspace-tools-"+java.util.UUID.randomUUID()
        val timeline=ChatTimeline(context.getSharedPreferences(key,0))
        val id=timeline.startCall("search_source",JSONObject().put("query","count"),"turn")
        val actions=TimelineActions(timeline,false,{},null,"",{},{emptyList()},{_,_->},null,{})
        val open=mutableStateOf(false)
        try {
            show {
                CompositionLocalProvider(LocalTimeline provides actions){
                    WorkspaceAssistant(open,WorkspaceView("编辑器","Main.kt"),"测试项目",
                        "你 · 搜索 count\n\n工具 · @$id",true,"",{}, {},false,{})
                }
            }.use {
                ui.onNodeWithContentDescription("工作区助手").performClick()
                ui.onNodeWithText("执行中").assertIsDisplayed()
                ui.runOnIdle {timeline.finishCall(id,"ok","已找到 2 个结果")}
                ui.onNodeWithContentDescription("已完成").assertIsDisplayed()
                ui.onNodeWithContentDescription("收起工作区助手").performClick()
                ui.waitForIdle()
                ui.onNodeWithContentDescription("工作区助手").performClick()
                ui.onNodeWithText("已找到 2 个结果").assertIsDisplayed()
            }
        }finally {context.deleteSharedPreferences(key)}
    }

    @Test fun workspaceButtonStillOpensWithUnreadableTurnSnapshot(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val key="workspace-test-"+java.util.UUID.randomUUID()
        val timeline=ChatTimeline(context.getSharedPreferences(key,0))
        timeline.openTurn(0,"broken")
        var readable=false
        val actions=TimelineActions(timeline,false,{},null,"",{},
            {if(readable)listOf(TurnChange("Main.kt",14,3)) else throw java.io.IOException("snapshot unavailable")},{_,_->},null,{})
        val open=mutableStateOf(false)
        try {
            show {
                CompositionLocalProvider(LocalTimeline provides actions){
                    WorkspaceAssistant(open,WorkspaceView("编辑器","Main.kt"),"测试项目",
                        "你 · 检查项目\n\n助手 · 检查完成",true,"",{}, {},false,{})
                }
            }.use {
                repeat(2){
                    ui.onNodeWithContentDescription("工作区助手").performClick()
                    ui.waitUntil(6000){ui.onAllNodesWithText("本轮快照不可用").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithContentDescription("撤销本轮").assertDoesNotExist()
                    ui.onNodeWithContentDescription("询问当前工作区").assertIsDisplayed()
                    if(it==1){
                        ui.runOnUiThread {readable=true}
                        ui.onNodeWithContentDescription("重试读取快照").performClick()
                        ui.onNodeWithContentDescription("撤销本轮").assertExists()
                        ui.onNodeWithText("+14").assertExists()
                        ui.onNodeWithText("-3").assertExists()
                        ui.onNodeWithText("已修改 1 个文件").performClick()
                        ui.onAllNodesWithText("+14").assertCountEquals(2)
                        ui.onAllNodesWithText("-3").assertCountEquals(2)
                    }
                    ui.onNodeWithContentDescription("收起工作区助手").performClick()
                    ui.waitForIdle()
                }
            }
        }finally {context.deleteSharedPreferences(key)}
    }

    @Test fun revealingMarkdownReusesTheCompleteTextAndLayout(){
        val marker=ReplyReveal("typing",0,true)
        val body="## 项目检查总结\n\n"+"已检查 **Gallery** 模块。".repeat(45)+"报告结束"
        show {AssistantReply(body,rememberChatMarkdown(),marker)}.use {scenario->
            ui.mainClock.autoAdvance=false
            try {
                var view:android.widget.TextView?=null
                ui.waitUntil(6000){
                    ui.mainClock.advanceTimeBy(32)
                    scenario.onActivity {activity->
                        view=(activity.window.decorView as android.view.ViewGroup).descendants
                            .filterIsInstance<android.widget.TextView>()
                            .firstOrNull {it.text.startsWith("项目检查总结") && it.layout!=null}
                    }
                    view!=null
                }
                val initial=ui.runOnUiThread {checkNotNull(view).let {it.text to it.layout}}
                assertTrue(initial.first.endsWith("报告结束"))
                repeat(4){
                    ui.mainClock.advanceTimeBy(48)
                    ui.runOnUiThread {
                        assertSame(initial.first,view!!.text)
                        assertSame(initial.second,view!!.layout)
                    }
                }
            }finally {ui.mainClock.autoAdvance=true}
        }
    }

    @Test fun typingResumesFollowingAfterReadingOlderMessages(){
        val transcript=(1..65).joinToString("\n\n"){"工具 · 构建项目 $it · 完成"}
        var draft by mutableStateOf("")
        show {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)){
                ChatPage(transcript,draft,{draft=it},{},false,false,"Codex",listOf("Codex"),{},{},true,null,
                    mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
            }
        }.use {
            val history=ui.onNode(hasScrollToIndexAction())
            val input=ui.onNodeWithContentDescription("消息")
            val back=ui.onNodeWithContentDescription("回到底部")
            history.performTouchInput {swipeDown(durationMillis=620)}
            ui.waitForIdle()
            back.assertIsDisplayed()
            input.performClick()
            ui.waitForIdle()
            back.assertDoesNotExist()
            history.performTouchInput {swipeDown(durationMillis=620)}
            ui.waitForIdle()
            back.assertIsDisplayed()
            input.performTextInput("继续")
            ui.waitForIdle()
            back.assertDoesNotExist()
            input.assertTextContains("继续")
        }
    }

    @Test fun firstChatFrameUsesTheMeasuredComposerAfterTabReturn(){
        val heights=mutableListOf<Float>()
        var tab by mutableIntStateOf(0)
        val layers=mutableListOf<Any?>()
        show {
            val glass=remember {GlassScene()}
            CompositionLocalProvider(LocalGlassScene provides glass){
                GlassNavigationLayout(tab,{tab=it}){
                    val current=tab
                    LaunchedEffect(current){
                        withFrameNanos { }
                        layers.add(glass.layer)
                    }
                    MainPage(tab,3,true){page->
                        if(page==0)Column(Modifier.fillMaxSize()){
                            ChatStack(true,history={modifier,inset,_->
                                SideEffect {heights.add(inset.value)}
                                Box(modifier)
                            }){_,_->Spacer(Modifier.height(104.dp))}
                        }
                    }
                }
            }
        }.use {
            ui.waitForIdle()
            ui.runOnIdle {tab=2}
            ui.waitForIdle()
            ui.runOnIdle {tab=0}
            ui.waitForIdle()
            ui.runOnIdle {
                assertTrue(heights.toString(),heights.size>=2 && heights.all {kotlin.math.abs(it-114f)<1f})
                assertEquals(3,layers.size)
                if(android.os.Build.VERSION.SDK_INT>=31)assertNotNull(layers.first())
                assertTrue(layers.all {it===layers.first()})
            }
        }
    }

    @Test fun scrollingFoldsAndRestoresComposerWithoutChangingTheDraft(){
        val transcript=(1..48).joinToString("\n\n"){"工具 · 构建项目 $it · 完成"}
        show {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)){
                ChatPage(transcript,"保留我的草稿",{},{},false,false,"Codex",listOf("Codex"),{},{},true,null,
                    mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
            }
        }.use {
            val menu=ui.onNodeWithContentDescription("模型，当前Codex")
            val draft=ui.onNodeWithContentDescription("消息")
            val send=ui.onNodeWithContentDescription("发送")
            val history=ui.onNode(hasScrollToIndexAction())
            val expanded=draft.fetchSemanticsNode().boundsInWindow.center.y
            menu.assertIsDisplayed()
            history.performTouchInput {swipeDown(durationMillis=620)}
            ui.waitForIdle()
            ui.onNodeWithContentDescription("回到底部").assertIsDisplayed()
            menu.assertIsNotDisplayed()
            send.assertIsDisplayed()
            assertTrue(draft.fetchSemanticsNode().boundsInWindow.center.y>expanded)
            draft.assertTextContains("保留我的草稿")
            history.performTouchInput {swipeUp(startY=height*.62f,endY=height*.16f,durationMillis=680)}
            ui.waitForIdle()
            menu.assertIsDisplayed()
            draft.assertTextContains("保留我的草稿")
        }
    }

    @Test fun longQueueScrollAndEdgeReorderAreDistinct(){
        val queue=PromptQueue()
        val draft=PendingPrompt("草稿",PromptTarget("","local",ModelEngine.Native,AgentMode.EXECUTE))
        repeat(13){queue.insert(it,draft.copy(text="步骤 $it"))}
        val actions=PromptActions(queue,draft,{_,_->false},{})
        show {
            CompositionLocalProvider(LocalPromptActions provides actions){
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
                    contentAlignment=androidx.compose.ui.Alignment.BottomCenter){
                    PromptDock {Spacer(Modifier.height(80.dp))}
                }
            }
        }.use {
            ui.onNodeWithContentDescription("提示词队列").performClick()
            val list=ui.onNodeWithTag("queue-viewport")
            val first=ui.onNodeWithTag("queued-0")
            first.assertIsDisplayed()
            list.performTouchInput {swipeUp(durationMillis=420)}
            first.assertIsNotDisplayed()
            ui.runOnIdle {assertEquals((0..12).map {"步骤 $it"},queue.waiting.map {it.text})}
            list.performTouchInput {swipeDown(durationMillis=360)}
            first.assertIsDisplayed()
            list.performTouchInput {down(topCenter.copy(y=height*.07f))}
            ui.mainClock.advanceTimeBy(800)
            list.performTouchInput {moveTo(bottomCenter.copy(y=height*.98f))}
            ui.mainClock.advanceTimeBy(2700)
            list.performTouchInput {up()}
            ui.runOnIdle {
                assertEquals("步骤 0",queue.waiting.last().text)
                assertEquals(13,queue.waiting.size)
            }
        }
    }

    @Test fun manageQueueWithoutReplacingDraft(){
        val queue=PromptQueue()
        val target=PromptTarget("","local",ModelEngine.Native,AgentMode.EXECUTE)
        fun item(text:String)=PendingPrompt(text,target,path="Main.kt")
        listOf("检查","构建","运行").forEachIndexed {i,t->queue.insert(i,item(t))}
        queue.pause()
        val actions=PromptActions(queue,item("未发送的草稿"),{_,_->false},{error("unexpected restore")})
        show {
            CompositionLocalProvider(LocalPromptActions provides actions){
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
                    contentAlignment=androidx.compose.ui.Alignment.BottomCenter){
                    PromptDock {Spacer(Modifier.height(80.dp))}
                }
            }
        }.use {
            ui.onNodeWithContentDescription("提示词队列").performClick()
            fun row(index:Int)=ui.onNodeWithTag("queued-$index")
            row(2).performTouchInput {down(center)}
            ui.mainClock.advanceTimeBy(780)
            row(2).performTouchInput {moveTo(center.copy(y=center.y-height*1.9f));up()}
            ui.runOnIdle {
                assertEquals(listOf("运行","检查","构建"),queue.waiting.map {it.text})
                assertTrue(queue.choosing)
            }
            row(1).performTouchInput {click()}
            val editor=ui.onNodeWithContentDescription("编辑排队请求")
            editor.assertIsDisplayed()
            ui.onNodeWithContentDescription("提示词队列").assertDoesNotExist()
            ui.onNodeWithTag("queue-viewport").assertDoesNotExist()
            ui.onNodeWithText("检查").assertIsDisplayed()
            editor.performTextReplacement("检查新配置")
            ui.onNodeWithContentDescription("保存请求").performClick()
            ui.runOnIdle {
                assertEquals(item("检查新配置"),queue.waiting[1])
                assertEquals("未发送的草稿",actions.draft.text)
            }
            row(0).performTouchInput {click()}
            editor.performTextReplacement("取消修改")
            ui.onNodeWithContentDescription("取消编辑").performClick()
            row(0).performTouchInput {swipe(center,centerLeft.copy(x=width*.32f),durationMillis=260)}
            ui.runOnIdle {assertEquals("运行",queue.waiting.first().text)}
            row(1).performTouchInput {swipeLeft(durationMillis=820)}
            ui.mainClock.advanceTimeBy(550)
            ui.runOnIdle {
                assertEquals(listOf("运行","构建"),queue.waiting.map {it.text})
                assertTrue(queue.paused)
            }
            row(0).performTouchInput {swipeLeft()}
            ui.mainClock.advanceTimeBy(550)
            ui.runOnIdle {assertEquals(listOf("构建"),queue.waiting.map {it.text})}
            row(0).performTouchInput {swipeLeft()}
            ui.mainClock.advanceTimeBy(640)
            ui.runOnIdle {
                assertTrue(queue.waiting.isEmpty())
                assertFalse(queue.choosing)
            }
        }
    }

    @Test fun typingDuringReplyKeepsStopInPlace(){
        var text by mutableStateOf("")
        val target=PromptTarget("","local",ModelEngine.Native,AgentMode.EXECUTE)
        val actions=PromptActions(PromptQueue(),PendingPrompt("检查",target),{_,_->true},{})
        show {
            CompositionLocalProvider(LocalPromptActions provides actions){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End,
                    verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    ChatSubmitActions(text,true,{},{ },"发送"){}
                }
            }
        }.use {
            fun bounds(label:String)=ui.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
            val stop=bounds("停止")
            ui.runOnIdle {text="检查"}
            ui.waitForIdle()
            val send=bounds("排队发送")
            assertEquals(stop,bounds("停止"))
            assertTrue(send.right<=stop.left && bounds("补充本轮要求").right<=send.left)
            ui.runOnIdle {text=""}
            ui.waitForIdle()
            ui.onNodeWithContentDescription("排队发送").assertDoesNotExist()
            assertEquals(stop,bounds("停止"))
        }
    }

    @Test fun longPressRequiresAnExplicitQueuePosition(){
        val queue=PromptQueue()
        val target=PromptTarget("","local",ModelEngine.Native,AgentMode.EXECUTE)
        val draft=PendingPrompt("构建",target)
        queue.insert(0,PendingPrompt("检查",target))
        queue.insert(1,PendingPrompt("安装",target))
        var taps=0
        var running by mutableStateOf(false)
        val actions=PromptActions(queue,draft,{index,item->queue.insert(index,item)},{})
        show {
            CompositionLocalProvider(LocalPromptActions provides actions){
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),contentAlignment=androidx.compose.ui.Alignment.BottomCenter){
                    PromptDock {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                            ChatSubmitActions(draft.text,running,null,if(running)({})else null,"发送"){taps++}
                        }
                    }
                }
            }
        }.use {
            val send=ui.onNodeWithContentDescription("发送")
            send.performTouchInput {click()}
            ui.runOnIdle {assertEquals(1,taps)}
            send.performTouchInput {down(center)}
            ui.mainClock.advanceTimeBy(1050)
            ui.onNodeWithText("构建").assertIsDisplayed()
            ui.onNodeWithText("插入此处").assertDoesNotExist()
            val over=ui.onNodeWithTag("queue-slot-1").assertIsDisplayed().fetchSemanticsNode().layoutInfo.coordinates
            val origin=send.fetchSemanticsNode().layoutInfo.coordinates
            val hover=ui.runOnUiThread {
                over.localToScreen(androidx.compose.ui.geometry.Offset(over.size.width/2f,over.size.height/2f))-
                    origin.localToScreen(androidx.compose.ui.geometry.Offset.Zero)
            }
            send.performTouchInput {moveTo(hover)}
            ui.mainClock.advanceTimeBy(400)
            send.performTouchInput {moveTo(center);up()}
            ui.runOnIdle {
                assertEquals(1,taps)
                assertEquals(2,queue.waiting.size)
                assertFalse(queue.choosing)
                running=true
            }
            val later=ui.onNodeWithContentDescription("排队发送")
            later.performTouchInput {down(center)}
            ui.mainClock.advanceTimeBy(1050)
            ui.runOnIdle {running=false}
            val button=later.fetchSemanticsNode().layoutInfo.coordinates
            val window=ui.onNodeWithTag("queue-slot-1").fetchSemanticsNode().layoutInfo.coordinates
            val targetPoint=ui.runOnUiThread {
                window.localToScreen(androidx.compose.ui.geometry.Offset(window.size.width/2f,window.size.height/2f))-
                    button.localToScreen(androidx.compose.ui.geometry.Offset.Zero)
            }
            later.performTouchInput {moveTo(targetPoint);up()}
            ui.runOnIdle {
                assertEquals(listOf("检查","构建","安装"),queue.waiting.map {it.text})
                assertEquals(1,taps)
                assertFalse(queue.choosing)
            }
        }
    }

    @Test fun sendingDismissesImeAndSlidesDockBack(){
        var message by mutableStateOf("hello")
        val heights=mutableListOf<Float>()
        var ime by mutableStateOf(false)
        show {
            GlassNavigationLayout(0,{}){
                val density=androidx.compose.ui.platform.LocalDensity.current
                val visible=WindowInsets.ime.getBottom(density)>WindowInsets.navigationBars.getBottom(density)
                val bottom=LocalDockInset.current
                SideEffect {ime=visible;heights.add(bottom.value)}
                Column(Modifier.fillMaxSize().padding(bottom=bottom)){
                    val draft=rememberSpeechDraft(message,{message=it})
                    ChatDraftField(draft,"消息","发送消息",3,Modifier.fillMaxWidth())
                    ChatSubmitActions(message,false,null,null,"发送"){message=""}
                }
            }
        }.use {
            val started=android.os.SystemClock.elapsedRealtime()
            ui.onNodeWithContentDescription("消息").performClick()
            ui.waitUntil(6000){ime}
            val elapsed=android.os.SystemClock.elapsedRealtime()-started
            android.util.Log.i("AideImeTest","first inset after $elapsed ms")
            if(InstrumentationRegistry.getArguments().getString("captureIme")=="yes"){
                val runner=InstrumentationRegistry.getInstrumentation()
                ui.waitForIdle()
                val image=runner.uiAutomation.takeScreenshot()
                java.io.File(runner.targetContext.getExternalFilesDir(null),"probe-ime.png").outputStream().use {
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                }
                image.recycle()
            }
            ui.runOnIdle {assertEquals(0f,heights.last());heights.clear()}
            ui.onNodeWithContentDescription("发送").performClick()
            ui.waitUntil(6000){!ime && message.isEmpty()}
            ui.waitForIdle()
            ui.onNodeWithContentDescription("消息").assertIsNotFocused()
            ui.runOnIdle {
                val end=heights.last()
                assertTrue(heights.toString(),end>0 && heights.any {it>0 && it<end})
            }
        }
    }

    @Test fun composerInsetsTrackMultilineDraftAndPreserveModeMenu(){
        val transcript=(1..18).joinToString("\n\n"){"你 · 项目 $it\n\n助手 · 第 $it 项完成"}
        var input by mutableStateOf("")
        var mode by mutableStateOf(AgentMode.EXECUTE)
        show {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()){
                Column(Modifier.safeDrawingPadding().padding(horizontal=chatGutter(),vertical=8.dp)){
                    ChatPage(transcript,input,{input=it},{},false,false,"Codex",listOf("Codex"),{},{},true,null,
                        mode=mode,chooseMode={mode=it},goal="",continueGoal={},finishGoal={},stop=null)
                }
            }
        }.use {scenario->
            fun assertTail(){
                ui.waitUntil(8000){
                    var end=Int.MAX_VALUE
                    scenario.onActivity {activity->
                        val view=(activity.window.decorView as android.view.ViewGroup).descendants.filterIsInstance<android.widget.TextView>()
                            .firstOrNull {it.text.contains("第 18 项完成") && it.height>0}
                        if(view!=null){
                            val xy=IntArray(2)
                            view.getLocationInWindow(xy)
                            end=xy[1]+view.height
                        }
                    }
                    end>0 && end<ui.onNodeWithContentDescription("消息").fetchSemanticsNode().boundsInWindow.top
                }
            }
            assertTail()
            ui.runOnIdle {input="第一行\n第二行\n第三行\n第四行"}
            ui.waitForIdle()
            assertTail()
            ui.onNodeWithContentDescription("模型，当前Codex").performClick()
            ui.onNodeWithText("Codex").performClick()
            ui.onNodeWithContentDescription("对话模式，当前执行").performClick()
            ui.onNodeWithText("计划").performClick()
            ui.onNodeWithContentDescription("关闭执行设置").performClick()
            ui.waitForIdle()
            ui.onNodeWithContentDescription("对话模式，当前计划").assertExists()
        }
    }

    @Test fun contextRingHasAMeasuredRangeOnlyWhenCapacityIsKnown(){
        var usage by mutableStateOf(ContextUsage(126,420))
        show {ContextRing(usage){WorkbenchIcon("send","发送",true,click={})}}.use {
            val range=SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
            val value=ui.onNode(range).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
            assertEquals(.3f,value.current,.001f)
            ui.runOnIdle {usage=ContextUsage(500)}
            ui.onNode(range).assertDoesNotExist()
            ui.onNodeWithContentDescription("发送").assertIsEnabled()
        }
    }

    @Test fun toolCardExpandsAndScrollsInline(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val key="inline-test-"+java.util.UUID.randomUUID()
        val timeline=ChatTimeline(context.getSharedPreferences(key,0))
        val id=timeline.startCall("read_file",JSONObject().put("path","main.kt"),"turn")
        var height=0
        var expanded by mutableStateOf(false)
        try {
            show {
                Box(Modifier.onSizeChanged {height=it.height}){
                    ToolActivityCard(id,timeline,toolRecord(timeline,id),false,expanded,450.dp){expanded=!expanded}
                }
            }.use {
                ui.onNodeWithText("执行中").performClick()
                ui.waitForIdle()
                ui.onNode(isDialog()).assertDoesNotExist()
                val expected=with(ui.density){308.dp.roundToPx()}
                assertTrue("height=$height expected=$expected",kotlin.math.abs(ui.runOnIdle {height}-expected)<=2)
                ui.runOnIdle {timeline.finishCall(id,"failed","测试错误",(1..120).joinToString("\n"){"line $it"})}
                ui.onNodeWithContentDescription("失败").assertIsDisplayed()
                val log=ui.onNode(hasScrollAction(),useUnmergedTree=true)
                log.assertIsDisplayed().performTouchInput {swipeDown()}
                val range=log.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                assertTrue(range.maxValue()>0f)
                log.performTouchInput {swipeUp()}
                ui.waitForIdle()
                assertTrue(range.value()>0f)
                ui.onNodeWithContentDescription("失败").performClick()
                ui.waitForIdle()
                assertTrue(ui.runOnIdle {height}<expected)
            }
        }finally {context.deleteSharedPreferences(key)}
    }

    @Test fun toolCardReservesPreviewThenCollapsesAfterCompletion(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val key="tool-test-"+java.util.UUID.randomUUID()
        val timeline=ChatTimeline(context.getSharedPreferences(key,0))
        val id=timeline.startCall("read_file",JSONObject().put("path","main.kt"),"turn")
        var height=0
        try{
            show {
                Box(Modifier.onSizeChanged {height=it.height}){
                    ToolActivityCard(id,timeline,toolRecord(timeline,id),pending=false){}
                }
            }.use {
                ui.onNodeWithText("执行中").assertIsDisplayed()
                val initial=ui.runOnIdle {height}
                assertTrue(initial>0)
                ui.runOnIdle {timeline.finishCall(id,"ok","已读取 main.kt","x".repeat(6000))}
                ui.onNodeWithContentDescription("已完成").assertIsDisplayed()
                assertTrue(ui.runOnIdle {height}<initial)
            }
        }finally {context.deleteSharedPreferences(key)}
    }

    @Test fun instantReceiptStillOpensAndCollapsesWithoutMovingTheRowDuringEntry(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val key="instant-tool-"+java.util.UUID.randomUUID()
        val timeline=ChatTimeline(context.getSharedPreferences(key,0))
        var call by mutableStateOf<String?>(null)
        var rowHeight=0
        try{
            show {
                Box(Modifier.onSizeChanged {rowHeight=it.height}){
                    call?.let {id-> ToolActivityCard(id,timeline,toolRecord(timeline,id),false,viewport=450.dp){} }
                }
            }.use {
                ui.waitForIdle()
                ui.mainClock.autoAdvance=false
                ui.runOnIdle {
                    val id=timeline.startCall("git_status",JSONObject(),"turn")
                    timeline.finishCall(id,"ok","工作区干净")
                    call=id
                }
                ui.mainClock.advanceTimeBy(144)
                val slot=ui.runOnIdle { rowHeight }
                val early=ui.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot.height
                ui.mainClock.advanceTimeBy(340)
                val open=ui.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot.height
                assertTrue("early=$early open=$open",early>0f && early<open)
                assertEquals(slot,ui.runOnIdle {rowHeight})
                ui.mainClock.advanceTimeBy(420)
                val closing=ui.runOnIdle {rowHeight}
                ui.mainClock.advanceTimeBy(500)
                val summary=ui.runOnIdle {rowHeight}
                assertTrue("$slot -> $closing -> $summary",slot>closing && closing>summary)
                ui.onNodeWithText("工作区干净").assertIsDisplayed()
                ui.onNode(hasScrollAction()).assertDoesNotExist()
            }
        }finally {
            ui.mainClock.autoAdvance=true
            context.deleteSharedPreferences(key)
        }
    }

    @Test fun toolOutputFollowsTheLatestMeasuredLine(){
        var log by mutableStateOf("首行")
        show {FollowingLog(log,Modifier.height(40.dp))}.use {
            ui.runOnIdle {log=List(20){"line "+it}.joinToString("\n")}
            ui.waitForIdle()
            val axis=ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(axis.maxValue()>0f)
            assertEquals(axis.maxValue(),axis.value(),1f)
        }
    }

    @Test fun userCanEditAnOptionBeforeAnswering() {
        val question = AgentQuestion("用哪个布局？",listOf("列表","网格"))
        show { AgentQuestionSheet(true,question){} }.use {
            ui.onNodeWithContentDescription("语音输入").assertIsDisplayed()
            ui.onNodeWithText("网格").performClick()
            assertFalse(question.answer.isCompleted)
            val field=ui.onNode(hasSetTextAction())
            field.assertTextContains("网格").performTextReplacement("grid with labels")
            field.assertTextContains("grid with labels")
            // The system IME resizes the sheet outside Compose's test clock.
            // Click once, after the button stops moving in window coordinates.
            val submit=ui.onNodeWithText("提交回答")
            var position=submit.fetchSemanticsNode().boundsInWindow
            var since=android.os.SystemClock.uptimeMillis()
            ui.waitUntil(5000){
                val current=submit.fetchSemanticsNode().boundsInWindow
                val now=android.os.SystemClock.uptimeMillis()
                if(position!=current){position=current;since=now}
                now-since>=350L
            }
            submit.assertIsEnabled().assertIsDisplayed().performClick()
            ui.waitForIdle()
            assertTrue(question.answer.isCompleted)
            assertEquals("grid with labels",runBlocking { question.answer.await() })
        }
    }

    @Test fun reviewReadsOnlyTheSelectedGitLayer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = java.util.UUID.randomUUID().toString()
        val root = WorkspaceStorage.open(context,id)
        try {
            org.eclipse.jgit.api.Git.init().setDirectory(root).call().use { git ->
                val one = root.resolve("first.txt")
                val two = root.resolve("second.txt")
                one.writeText("first"); two.writeText("second")
                git.add().addFilepattern(".").call()
                git.commit().setMessage("base").setAuthor("Test","test@localhost").setCommitter("Test","test@localhost").call()
                one.writeText("only-in-index")
                git.add().addFilepattern("first.txt").call()
                two.writeText("only-in-worktree")
                val repo = ProjectGit(Workspace(context,id))
                val staged = repo.reviewPatch(null,"暂存区")
                val working = repo.reviewPatch(null,"工作区")
                assertTrue("only-in-index" in staged); assertFalse("only-in-worktree" in staged)
                assertTrue("only-in-worktree" in working); assertFalse("only-in-index" in working)
            }
        } finally {
            root.deleteRecursively()
            privateProjectDir(context,id).deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(context).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    @Test fun skipDoesNotSelectADefault() {
        val question = AgentQuestion("选择目标",listOf("A","B"))
        show { AgentQuestionSheet(true,question){} }.use {
            ui.onNodeWithText("提交回答").assertIsNotEnabled()
            ui.onNodeWithText("跳过").performClick()
            assertTrue(question.answer.isCompleted)
            assertNull(runBlocking { question.answer.await() })
        }
    }
}
