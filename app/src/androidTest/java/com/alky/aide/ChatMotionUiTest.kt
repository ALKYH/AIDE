package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.util.UUID

class ChatMotionUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext
    private val id="motion-"+UUID.randomUUID()
    private val timeline=ChatTimeline(context.getSharedPreferences(id,0))
    private val actions=TimelineActions(timeline,true,{},null,"",{},{emptyList()},{_,_->},null,{})
    private var transcript by mutableStateOf("")
    private var controls by mutableStateOf<ChatControls?>(null)
    private fun controlsFor(files:List<ChatAttachment> = emptyList(),question:AgentQuestion?=null):ChatControls=ChatControls(
        files,{controls=controlsFor(files-it)},{},null,"",{emptyList()},false,false,false,"",emptyList(),null,
        null,null,{},{emptyList()},emptyList(),null,{},if(question==null)null else ({}),emptyList(),{},{},false,question)
    private var draft by mutableStateOf("帮我整理这个项目的构建配置")
    @After fun cleanup(){ui.mainClock.autoAdvance=true;context.deleteSharedPreferences(id)}

    private fun show():ActivityScenario<Studio>{
        return ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity {host->
            host.setContent {
                AideTheme(timeline.prefs,false){
                    CompositionLocalProvider(LocalTimeline provides actions,LocalChatControls provides controls){
                        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp)){
                            ChatPage(transcript,draft,{draft=it},{
                                timeline.sendMotion.begin(0,draft)
                                transcript="你 · "+draft
                                draft=""
                            },false,false,"本地",listOf("本地"),{},{},true,null,
                                mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                        }
                    }
                }
            }
        }
    }

    private fun frame(name:String){
        if(InstrumentationRegistry.getArguments().getString("captureChatMotion")!="yes")return
        ui.waitForIdle()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(260)
        val bitmap=instrumentation.uiAutomation.takeScreenshot()
        context.openFileOutput("motion-$name.png",0).use {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        if(name.startsWith("arrival-") || name.startsWith("thought-"))java.io.File(context.getExternalFilesDir(null),"probe-$name.png")
            .outputStream().use {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        bitmap.recycle()
    }

    @Test fun longHistorySkipsWithdrawnTurnsAndKeepsExactContextTail(){
        val prefix="旧记录\n\n你 · 任务\n\n助手 · "+"甲".repeat(13000)
        val removed="\n\n你 · 已撤销\n\n助手 · 不应发送"
        timeline.openTurn(prefix.length+2,"withdrawn")
        timeline.markUndone("withdrawn")
        val call=timeline.startCall("read_file",JSONObject(),"active")
        timeline.finishCall(call,"ok","已读取")
        val end="\n\n你 · 下一轮\n\n工具 · @$call\n\n"+encodeChatLine("助手 · 正文\n\n你 · 引用")
        assertEquals("旧记录\n",timeline.history("旧记录"))
        assertEquals(("旧记录\n你 · 任务\n助手 · "+"甲".repeat(13000)+
            "\n你 · 下一轮\n工具 · read_file · 已读取\n助手 · 正文\n\n你 · 引用\n").takeLast(12000),
            timeline.history(prefix+removed+end))
        assertEquals(("旧记录\n你 · 任务\n助手 · "+"甲".repeat(13000)+"\n").takeLast(12000),
            timeline.history(prefix+removed))
    }

    @Test fun manuallyDismissedImeStaysHiddenWithDraftFocused(){
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT>=30)
        show().use {scenario->
            val type=android.view.WindowInsets.Type.ime()
            lateinit var view:android.view.View
            scenario.onActivity {view=it.window.decorView}
            fun open()=ui.runOnUiThread {view.rootWindowInsets.getInsets(type).bottom>0}
            val field=ui.onNodeWithContentDescription("消息")
            field.performClick()
            ui.waitUntil(6000){open()}
            ui.waitForIdle()
            ui.runOnUiThread {view.windowInsetsController?.hide(type)}
            ui.waitUntil(3000){!open()}
            android.os.SystemClock.sleep(1000)
            field.assertIsFocused()
            assertFalse(open())
        }
    }

    @Test fun sendOriginMovesToMeasuredBubbleAndDoesNotReplay(){
        show().use {
            ui.waitForIdle()
            frame("ready")
            ui.mainClock.autoAdvance=false
            ui.onNodeWithContentDescription("发送").performClick()
            ui.mainClock.advanceTimeBy(64)
            repeat(15){
                if(timeline.sendMotion.current?.target==null){
                    android.os.SystemClock.sleep(20)
                    ui.mainClock.advanceTimeByFrame()
                }
            }
            val flight=ui.runOnIdle {requireNotNull(timeline.sendMotion.current)}
            assertNotNull(flight.target)
            assertTrue(flight.surface.top>flight.target!!.top)
            frame("start")
            ui.mainClock.advanceTimeBy(110)
            frame("rise")
            ui.mainClock.advanceTimeBy(85)
            assertTrue(flight.progress.value in .1f.. .65f)
            frame("air")
            ui.mainClock.advanceTimeBy(165)
            frame("approach")
            ui.mainClock.advanceTimeBy(480)
            frame("end")
            ui.runOnIdle {assertNull(timeline.sendMotion.current);assertEquals("",draft)}
        }
    }

    @Test fun wrappedDraftMovesAndRemainsSelectableAtItsDestination(){
        val request="先阅读项目中的构建脚本，\n整理当前依赖的模块和版本，然后按优先级列出调整建议。"
        draft=request
        show().use {
            ui.onNodeWithContentDescription("消息").performClick()
            ui.waitForIdle()
            frame("multi-before")
            ui.mainClock.autoAdvance=false
            ui.onNodeWithContentDescription("发送").performClick()
            ui.mainClock.advanceTimeBy(64)
            repeat(15){if(timeline.sendMotion.current?.target==null){
                android.os.SystemClock.sleep(18);ui.mainClock.advanceTimeByFrame()
            }}
            ui.mainClock.advanceTimeBy(209)
            frame("multi-air")
            ui.runOnIdle {assertNotNull(timeline.sendMotion.current?.target)}
            ui.mainClock.advanceTimeBy(540)
            frame("multi-end")
            ui.runOnIdle {assertEquals("你 · "+request,transcript);assertNull(timeline.sendMotion.current)}
        }
    }

    @Test fun programmaticFollowUsesTheMotionLayerAndReleasesItAtRest(){
        lateinit var list:androidx.compose.foundation.lazy.LazyListState
        var effect:ScrollMotion?=null
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {activity->
            activity.onActivity {host->
                host.setContent {
                    AideTheme(timeline.prefs,false){
                        list=androidx.compose.foundation.lazy.rememberLazyListState()
                        val motion=rememberScrollMotion(list)
                        SideEffect {effect=motion}
                        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().safeDrawingPadding()
                            .padding(24.dp).chatBackdrop(null,list,motion),state=list){
                            items(100){i->
                                top.yukonga.miuix.kmp.basic.Text("第 $i 项 · Kotlin 编译目标与插件版本一致",
                                    Modifier.padding(vertical=10.dp),style=chatBody())
                            }
                        }
                    }
                }
            }
            ui.waitForIdle()
            org.junit.Assume.assumeTrue(effect!=null && android.animation.ValueAnimator.areAnimatorsEnabled())
            val motion=checkNotNull(effect)
            ui.mainClock.autoAdvance=false
            ui.runOnIdle {assertEquals(0,motion.level)}
            repeat(8){
                ui.runOnIdle {motion.follow(list.dispatchRawDelta(21f))}
                ui.mainClock.advanceTimeByFrame()
            }
            ui.runOnIdle {assertTrue(motion.level>0)}
            frame("thought-follow")
            ui.mainClock.advanceTimeBy(320)
            ui.runOnIdle {assertEquals(0,motion.level)}
            frame("thought-rest")
        }
    }

    @Test fun streamingPreviewScrollsWithinThreeLinesWithoutMovingTheComposer(){
        val trace=TurnSummary("first",0,"t")
        timeline.thinking.value=trace
        transcript="你 · 帮我检查依赖"
        trace.append("part",0,"检查模块的版本声明，确认 Kotlin 编译目标与 Gradle 插件的兼容性。\n核对项目清单和依赖约束。")
        show().use {
            ui.waitForIdle()
            val first=ui.onNodeWithText("检查模块",substring=true,useUnmergedTree=true)
            val height=first.fetchSemanticsNode().boundsInRoot.height
            ui.runOnIdle {trace.append("part",0,"\n查找版本目录中的插件别名。\n逐项检查项目里的构建脚本、依赖锁定文件和本地缓存，确认哪些模块需要更新。")}
            ui.waitForIdle()
            frame("thought-live")
            val axis=first.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(axis.maxValue()>0f)
            assertEquals(axis.maxValue(),axis.value(),1f)
            assertEquals(height,first.fetchSemanticsNode().boundsInRoot.height,1f)
            ui.onNodeWithText("正在思考").performClick()
            ui.onNodeWithText("检查模块",substring=true).assertIsDisplayed()
            ui.runOnIdle {trace.flush()}
            ui.mainClock.advanceTimeBy(1050)
            ui.onNodeWithText("检查模块",substring=true).assertDoesNotExist()
            ui.onNodeWithText("思考摘要").assertIsDisplayed()
        }
    }

    @Test fun progressAndToolInSameFrameShowBeforeFolding(){
        val trace=TurnSummary("first",0,"t")
        timeline.openTurn(0,"t")
        timeline.thinking.value=trace
        transcript="你 · 检查构建脚本"
        show().use {
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            ui.runOnIdle {
                trace.append("progress",0,"检查应用的构建脚本。\n接下来读取依赖声明。",complete=true)
                trace.flush()
                val call=timeline.startCall("read_file",JSONObject().put("path","build.gradle.kts"),"t")
                transcript+="\n\n工具 · @$call"
            }
            ui.mainClock.advanceTimeBy(380)
            ui.onNodeWithText("检查应用的构建脚本",substring=true).assertIsDisplayed()
            ui.mainClock.advanceTimeBy(1200)
            ui.onNodeWithText("检查应用的构建脚本",substring=true).assertDoesNotExist()
            ui.onNodeWithText("接下来读取依赖声明。").assertIsDisplayed()
        }
    }

    @Test fun separateThoughtAndProgressStayBeforeTheirOwnToolAfterReopen(){
        val trace=TurnSummary("first",0,"t")
        timeline.openTurn(0,"t")
        timeline.thinking.value=trace
        transcript="你 · 检查两个文件"
        repeat(2){n->
            trace.nextRequest()
            trace.append("native",0,"思考步骤$n")
            trace.append("progress",0,"当前进度$n",complete=true)
            trace.flush()
            val call=timeline.startCall("read_file",JSONObject().put("path","step$n.kt"),"t")
            transcript+="\n\n工具 · @$call"
            timeline.finishCall(call,"ok","回执$n")
        }
        trace.nextRequest()
        trace.append("native",0,"最终核验")
        timeline.finishSummary(trace)
        transcript+="\n\n助手 · 已完成"
        val fresh=ChatTimeline(timeline.prefs)
        val grouped=fresh.groups.read(fresh.rows.read(transcript,false),fresh::toolKind)
        assertEquals(4,grouped.rows.size)
        assertEquals(0,grouped.batches.size)
        repeat(2){i->
            val saved=fresh.prelude(grouped.rows[i+1].body.drop(1))
            assertEquals(listOf(SummaryPart(false,"思考步骤$i"),SummaryPart(true,"当前进度$i")),saved)
        }
        assertEquals("最终核验",timeline.prefs.getString("summary.t",null))
        assertFalse(timeline.history(transcript).contains("当前进度"))
        show().use {
            ui.mainClock.advanceTimeBy(1400)
            fun y(s:String)=ui.onNodeWithText(s,useUnmergedTree=true).fetchSemanticsNode().boundsInRoot.top
            assertTrue(y("思考步骤0")<y("当前进度0"))
            assertTrue(y("当前进度0")<y("思考步骤1"))
            assertTrue(y("当前进度1")<y("最终核验"))
        }
    }

    @Test fun largeToolBatchDoesNotHideOngoingThought(){
        val trace=TurnSummary("first",0,"t")
        timeline.openTurn(0,"t")
        timeline.thinking.value=trace
        val ids=(0..5).map {timeline.startCall("read_file",JSONObject().put("path","Module$it.kt"),"t","b")}
        ids.forEach {timeline.finishCall(it,"ok","已读取依赖版本")}
        transcript="你 · 比对模块"+ids.joinToString(""){"\n\n工具 · @$it"}
        trace.append("new",0,"正在逐项比较模块之间的依赖约束。")
        show().use {
            ui.waitForIdle()
            ui.mainClock.advanceTimeBy(1450)
            ui.onNodeWithText("正在思考").assertIsDisplayed()
            ui.onNodeWithText("正在逐项比较",substring=true).assertIsDisplayed()
            frame("thought-tools")
        }
    }

    @Test fun summaryFoldsWhenCompletedAndReopensWithoutChangingHistory(){
        val trace=TurnSummary("first",0,"t")
        timeline.openTurn(0,"t")
        timeline.thinking.value=trace
        transcript="你 · 检查项目结构"
        trace.append("first",0,"检查构建配置\n对比调试环境和发布环境")
        show().use {
            ui.onNodeWithText("对比调试环境和发布环境",substring=true).assertIsDisplayed()
            ui.runOnIdle {
                trace.append("second",0,"确认入口文件和目标平台")
                timeline.finishSummary(trace)
            }
            ui.mainClock.advanceTimeBy(1100)
            ui.onNodeWithText("确认入口文件和目标平台").assertIsDisplayed()
            ui.onNodeWithText("检查构建配置",substring=true).assertDoesNotExist()
            frame("thought-folded")
            ui.onNodeWithText("思考摘要").performClick()
            ui.onNodeWithText("检查构建配置",substring=true).assertIsDisplayed()
            frame("thought-history")
            ui.runOnIdle {assertFalse(timeline.history(transcript).contains("入口文件"))}
        }
    }

    @Test fun groupChildrenAreStaggeredAndExpandable(){
        transcript="你 · 看看项目有哪些文件，检查一下版本状态"
        show().use {
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            val calls=ui.runOnIdle {
                listOf("list_files","read_file","git_status").map {name->
                    timeline.startCall(name,JSONObject().put("path","Main.kt"),"t","b").also {transcript+="\n\n工具 · @"+it}
                }
            }
            ui.mainClock.advanceTimeBy(144)
            frame("batch-start")
            ui.mainClock.advanceTimeBy(166)
            frame("batch-middle")
            ui.mainClock.advanceTimeBy(510)
            frame("batch-open")
            ui.onNodeWithText("3 项").assertDoesNotExist()
            ui.onNodeWithText("工具组").assertDoesNotExist()
            ui.onNodeWithContentDescription("收起工具组").assertExists()
            ui.runOnIdle {calls.forEachIndexed {i,call->
                timeline.finishCall(call,if(i==2)"failed" else "ok",listOf("Main.kt","已读取 Main.kt","尚未初始化仓库")[i])
            }}
            ui.mainClock.advanceTimeBy(176)
            frame("batch-tint")
            ui.mainClock.advanceTimeBy(750)
            frame("batch-done")
            fun coverY()=ui.onNodeWithText("Git 状态").fetchSemanticsNode().boundsInRoot.top
            val startY=coverY()
            ui.onNodeWithContentDescription("收起工具组").performClick()
            ui.mainClock.advanceTimeBy(144)
            val between=coverY()
            frame("deck-fold")
            ui.mainClock.advanceTimeBy(540)
            val endY=coverY()
            assertTrue("cover $startY → $between → $endY",startY>between && between>endY)
            ui.onNodeWithContentDescription("失败").assertIsDisplayed()
            ui.onNodeWithText("尚未初始化仓库").assertIsDisplayed()
            ui.onNodeWithText("列出文件").assertDoesNotExist()
            ui.onNodeWithText("读取文件").assertDoesNotExist()
            frame("batch-closed")
            ui.onNodeWithContentDescription("展开工具组").performClick()
            ui.mainClock.advanceTimeBy(200)
            frame("deck-open")
            assertTrue(coverY() in (endY+1)..(startY-1))
            ui.mainClock.autoAdvance=true
            ui.waitForIdle()
            ui.onNodeWithContentDescription("失败").performClick()
            ui.waitForIdle()
            ui.onNodeWithText("git_status",substring=true).assertExists()
            ui.onNode(isDialog()).assertDoesNotExist()
        }
    }

    @Test fun foldedCoverTracksNewCallsAndKeepsDetailsInteractive(){
        transcript="你 · 查找入口"
        fun append(name:String,result:String){
            val id=timeline.startCall(name,JSONObject(),"t")
            timeline.finishCall(id,"ok",result)
            transcript+="\n\n工具 · @$id"
        }
        append("list_files","Main.kt")
        append("read_file","初次读取")
        show().use {
            ui.onNodeWithContentDescription("收起工具组").performClick()
            ui.onNodeWithText("初次读取").assertIsDisplayed().performClick()
            ui.onNodeWithText("read_file",substring=true).assertIsDisplayed()
            ui.onNodeWithContentDescription("展开工具组").assertIsDisplayed()
            ui.onNodeWithText("读取文件").performClick()
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            ui.runOnIdle {append("search_source","发现第三处调用")}
            ui.mainClock.advanceTimeBy(160)
            frame("deck-next")
            ui.mainClock.autoAdvance=true
            ui.waitForIdle()
            ui.onNodeWithText("发现第三处调用").assertIsDisplayed()
            ui.onNodeWithText("初次读取").assertDoesNotExist()
            ui.onNodeWithContentDescription("展开工具组").assertIsDisplayed()
            frame("deck-replaced")
            ui.onNodeWithContentDescription("展开工具组").performClick()
            ui.onNodeWithText("初次读取").assertIsDisplayed()
            ui.onNodeWithText("发现第三处调用").assertIsDisplayed()
            ui.onNodeWithText("列出文件").assertIsDisplayed()
        }
    }

    @Test fun sixthToolFoldsLiveAndRespectsManualReopen(){
        transcript="你 · 依次更新文件"
        fun append(n:Int){
            val id=timeline.startCall("write_file",JSONObject(),"t")
            timeline.finishCall(id,"ok","写入第 $n 份")
            transcript+="\n\n工具 · @$id"
        }
        (1..5).forEach(::append)
        show().use {
            ui.onNodeWithText("5 次调用",useUnmergedTree=true).assertExists()
            ui.onNodeWithContentDescription("收起工具组").assertExists()
            ui.onNodeWithText("写入第 1 份").assertExists()
            ui.mainClock.autoAdvance=false
            ui.runOnIdle {append(6)}
            ui.mainClock.advanceTimeBy(140)
            ui.onNodeWithText("写入第 1 份",useUnmergedTree=true).assertExists()
            ui.mainClock.autoAdvance=true
            ui.waitForIdle()
            ui.onNodeWithText("6 次调用",useUnmergedTree=true).assertIsDisplayed()
            frame("six-folded")
            ui.onNodeWithText("写入第 1 份").assertDoesNotExist()
            ui.onNodeWithText("写入第 6 份").assertIsDisplayed()
            ui.onNodeWithContentDescription("展开工具组").performClick()
            ui.waitForIdle()
            ui.runOnIdle {append(7)}
            ui.onNodeWithText("7 次调用",useUnmergedTree=true).assertExists()
            ui.onNodeWithContentDescription("收起工具组").assertExists()
            ui.onNodeWithText("写入第 6 份").assertExists()
            ui.onNodeWithText("写入第 7 份").assertExists()
        }
    }

    @Test fun longReadDeckKeepsFailuresAndPagesOlderCalls(){
        transcript="你 · 检查项目"
        val names=listOf("list_root","list_files","search_source","read_file","git_diff","read_lines","inspect_asset","git_status","inspect_release")
        val ids=names.mapIndexed {index,name->
            timeline.startCall(name,JSONObject(),"t",if(index in 1..4)"old" else null).also {
                if(index>0)timeline.finishCall(it,"ok","读取结果 $index")
                transcript+="\n\n工具 · @$it"
            }
        }
        show().use {
            ui.onNodeWithContentDescription("展开工具组").assertIsDisplayed()
            ui.onNodeWithText("9 次读取",useUnmergedTree=true).assertExists()
            ui.onNodeWithText("读取结果 8").assertIsDisplayed()
            ui.onNodeWithText("读取结果 7").assertDoesNotExist()
            ui.runOnIdle {ChatTimeline(timeline.prefs).finishCall(ids.first(),"failed","目录访问失败")}
            ui.onNodeWithText("1 失败",useUnmergedTree=true).assertIsDisplayed()
            frame("reads-folded")
            ui.onNodeWithContentDescription("展开工具组").performClick()
            ui.onNodeWithText("读取结果 7").assertExists()
            ui.onNodeWithText("读取结果 1").assertDoesNotExist()
            frame("reads-page")
            ui.onNodeWithContentDescription("更早的工具调用").performSemanticsAction(SemanticsActions.OnClick)
            ui.onNodeWithText("目录访问失败").assertExists()
            ui.onNodeWithText("读取结果 7").assertDoesNotExist()
            ui.onNodeWithText("读取结果 8").assertExists()
            ui.onNodeWithContentDescription("更新的工具调用").performSemanticsAction(SemanticsActions.OnClick)
            ui.onNodeWithText("读取结果 7").assertExists()
            ui.onNodeWithText("目录访问失败").assertDoesNotExist()
        }
    }

    @Test fun composerMovesForAttachmentsAndQuestionsThenRestoresDraft(){
        val file=ChatAttachment.capture("app/Main.kt","class Main")
        controls=controlsFor()
        val request=draft
        show().use {
            fun inputY()=ui.onNodeWithContentDescription("消息").fetchSemanticsNode().boundsInRoot.top
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            ui.runOnIdle {controls=controlsFor(listOf(file))}
            ui.mainClock.advanceTimeBy(130)
            frame("attachment-enter")
            ui.mainClock.autoAdvance=true
            ui.onNodeWithText("Main.kt").assertIsDisplayed()
            assertTrue(inputY()>0f)
            ui.onNodeWithContentDescription("移除附件 app/Main.kt").performClick()
            ui.onNodeWithText("Main.kt").assertDoesNotExist()
            val question=AgentQuestion("选择构建方式",listOf("调试","发布"))
            ui.runOnIdle {controls=controlsFor(question=question)}
            ui.onNodeWithText("调试").assertIsDisplayed()
            ui.onNodeWithContentDescription("消息").assertDoesNotExist()
            frame("question")
            ui.mainClock.autoAdvance=false
            ui.runOnIdle {controls=controlsFor()}
            ui.mainClock.advanceTimeBy(100)
            frame("question-exit")
            ui.mainClock.autoAdvance=true
            ui.onNodeWithContentDescription("消息").assertIsDisplayed()
            ui.onNodeWithText("调试").assertDoesNotExist()
            assertEquals(request,draft)
        }
    }

    @Test fun nestedLogClearsFloatingComposer(){
        transcript=(1..12).joinToString("\n\n"){"你 · 历史消息 $it"}
        for(name in listOf("list_files","read_file")){
            val call=timeline.startCall(name,JSONObject(),"t")
            timeline.finishCall(call,"ok","已完成",(1..60).joinToString("\n"){"输出 $it"})
            transcript+="\n\n工具 · @$call"
        }
        transcript+="\n\n助手 · 文件检查完毕"
        show().use {
            ui.waitForIdle()
            ui.onNodeWithText("读取文件").assertIsDisplayed().performClick()
            ui.waitForIdle()
            frame("nested-log")
            val log=ui.onNode(hasScrollAction() and hasAnyDescendant(hasText("read_file",substring=true))
                and hasScrollToIndexAction().not(),useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
            val input=ui.onNodeWithContentDescription("消息").fetchSemanticsNode().boundsInRoot
            assertTrue("log=$log, input=$input",log.bottom+with(ui.density){16.dp.toPx()}<=input.top)
        }
    }

    @Test fun sameFrameReceiptsStartNeutralAndRevealOnlyAfterEntry(){
        transcript="你 · 读取两份文件"
        show().use {
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            ui.runOnIdle {
                listOf("ok","failed").forEachIndexed {i,state->
                    val call=timeline.startCall("read_file",JSONObject().put("path","notes$i.md"),"t","pair")
                    transcript+="\n\n工具 · @$call"
                    timeline.finishCall(call,state,if(i==0)"核对成功" else "文件不存在")
                }
            }
            ui.mainClock.advanceTimeBy(352)
            ui.onAllNodesWithText("执行中").assertCountEquals(2)
            ui.onNodeWithContentDescription("已完成").assertDoesNotExist()
            ui.onNodeWithContentDescription("失败").assertDoesNotExist()
            ui.onNodeWithText("核对成功").assertDoesNotExist()
            ui.onNodeWithText("文件不存在").assertDoesNotExist()
            frame("arrival-neutral")
            ui.mainClock.advanceTimeBy(338)
            frame("arrival-feedback")
            ui.mainClock.advanceTimeBy(850)
            ui.onNodeWithContentDescription("已完成").assertIsDisplayed()
            ui.onNodeWithContentDescription("失败").assertIsDisplayed()
            ui.onNodeWithText("核对成功").assertIsDisplayed()
            ui.onNodeWithText("文件不存在").assertIsDisplayed()
            frame("arrival-settled")
        }
    }

    @Test fun toolEntrySurvivesReparentingWithoutReplayingHistory(){
        transcript="你 · 查找项目入口"
        show().use {
            ui.waitForIdle()
            ui.mainClock.autoAdvance=false
            val first=ui.runOnIdle {
                timeline.startCall("list_files",JSONObject(),"t").also {transcript+="\n\n工具 · @$it"}
            }
            ui.mainClock.advanceTimeBy(128)
            val before=ui.runOnIdle {checkNotNull(timeline.arrival(first)).progress}
            assertTrue(before>0f && before<.5f)
            frame("arrival-start")
            ui.runOnIdle {
                val next=timeline.startCall("read_file",JSONObject().put("path","Main.kt"),"t")
                transcript+="\n\n工具 · @$next"
            }
            ui.mainClock.advanceTimeBy(155)
            val after=ui.runOnIdle {checkNotNull(timeline.arrival(first)).progress}
            assertTrue(after>before && after<1f)
            frame("arrival-group")
            ui.mainClock.advanceTimeBy(660)
            ui.runOnIdle {
                assertNull(timeline.arrival(first))
                assertNull(ChatTimeline(timeline.prefs).arrival(first))
            }
            frame("arrival-end")
        }
    }

    @Test fun newSingleCallsJoinThePreviousFamilyOnly(){
        val first=timeline.startCall("read_file",JSONObject(),"t")
        timeline.finishCall(first,"ok","已读取入口")
        transcript="你 · 检查项目\n\n工具 · @$first"
        show().use {
            ui.onNodeWithText("已读取入口").assertIsDisplayed()
            ui.mainClock.autoAdvance=false
            ui.runOnIdle {
                val second=timeline.startCall("search_source",JSONObject(),"t",familyBatch=true)
                transcript+="\n\n工具 · @$second"
            }
            ui.mainClock.advanceTimeBy(150)
            ui.onNodeWithText("已读取入口").assertIsDisplayed()
            frame("joining")
            ui.mainClock.autoAdvance=true
            ui.onNodeWithText("文件读取").assertDoesNotExist()
            ui.onNodeWithText("2 项").assertDoesNotExist()
            ui.onNodeWithContentDescription("收起工具组").assertIsDisplayed()
            ui.onNodeWithText("已读取入口").assertIsDisplayed()
        }
    }
}
