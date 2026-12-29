package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The real composer and message renderer with isolated attachment metadata.
 * AttachmentUiTest exercises the system picker and upload separately. */
class ChatContextUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private val context=run.targetContext
    private val id="context-"+UUID.randomUUID()
    private val timeline=ChatTimeline(context.getSharedPreferences(id,0))
    private val actions=TimelineActions(timeline,false,{},null,"",{},{emptyList()},{_,_->},null,{})
    private val selection=ChatAttachment.capture("src/Gallery.kt","a\nb\nc\nd\n",2,5)
    private val reference=DeviceChatFolder("content://fixture/tree/work","设计资料")
    private val brief=DeviceChatFile("content://fixture/brief","设计规范.pdf","application/pdf")
    private val notes=DeviceChatFile("content://fixture/notes","更新说明.md","text/markdown")
    private var files by mutableStateOf(emptyList<DeviceChatFile>())
    private var code by mutableStateOf(emptyList<ChatAttachment>())
    private var folder by mutableStateOf<DeviceChatFolder?>(null)
    private var draft by mutableStateOf("")
    private val commands=mutableListOf<String>()

    @After fun clean(){context.deleteSharedPreferences(id)}

    private fun controls(global:Boolean)=ChatControls(
        attachments=code,remove={code=code-it},attach={code=listOf(ChatAttachment.capture(it,"source"))},
        selection=if(global)null else ({code=listOf(selection)}),
        currentPath=if(global)"" else selection.path,files={listOf(selection.path,"README.md")},
        codex=true,resumable=false,reviewable=!global,phase="",plan=emptyList(),usage=null,
        steer=null,stop=null,command={commands.add(it)},commits={emptyList()},levels=emptyList(),effort=null,
        chooseEffort={},openQuestion=null,deviceFiles=files,removeDevice={files=files-it},
        pickDevice={files=listOf(brief,notes)},preparingFiles=false,
        skills=if(global)emptyList() else studioSkills.filter {it.command in listOf("/overview","/test","/kotlin-run")},
        global=global,folder=folder,pickFolder={folder=reference},removeFolder={folder=null},
        selectWorkspace={},viewScheme=if(global)null else ({_:String->})
    )

    private fun show(global:Boolean,dark:Boolean,narrow:Boolean=false,transcript:String="")=
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity {host->
            host.setContent {
                SideEffect {
                    WindowCompat.getInsetsController(host.window,host.window.decorView).apply {
                        isAppearanceLightStatusBars=!dark
                        isAppearanceLightNavigationBars=!dark
                    }
                }
                val density=if(narrow)Density(context.resources.displayMetrics.widthPixels/320f,1.2f) else LocalDensity.current
                CompositionLocalProvider(LocalDensity provides density,LocalTimeline provides actions,
                    LocalWorkspaceMotion provides remember {WorkspaceMotion()},LocalChatControls provides controls(global)){
                    AideTheme(timeline.prefs,dark){
                        GlassNavigationLayout(0,{}){
                            Column(Modifier.fillMaxSize()){
                                ProjectBar("相册",0,false,true,if(global)"全局" else "项目",{},{},
                                    leading={_->AideWordmark()},trailing={ActionIcon("history","对话历史"){}})
                                Column(Modifier.fillMaxSize().padding(horizontal=chatGutter())
                                    .padding(bottom=WorkbenchGap+LocalDockInset.current)){
                                    ChatPage(transcript,draft,{draft=it},{},false,false,"本地",listOf("本地"),{},{},true,null,
                                        mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                                }
                            }
                        }
                    }
                }
            }
        }

    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("contextCapture")!="yes")return
        ui.waitForIdle()
        run.waitForIdleSync()
        android.os.SystemClock.sleep(450)
        val frame=run.uiAutomation.takeScreenshot()
        try {
            File(context.getExternalFilesDir(null),"context-$name.png").outputStream().use {
                check(frame.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }finally{frame.recycle()}
    }

    private fun node(matcher:SemanticsMatcher):SemanticsNodeInteraction{
        ui.waitUntil(6000){ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return ui.onAllNodes(matcher).onFirst()
    }
    private fun openMenu(){
        node(hasContentDescription("添加上下文与操作")).performClick()
        node(hasText("添加附件")).assertIsDisplayed()
    }

    @Test fun toolchainGuidanceIsOpenedOnceByTheChatMenu(){
        show(global=false,dark=false).use {
            openMenu()
            node(hasText("生成工具链方案")).performScrollTo().performClick()
            ui.runOnIdle {
                assertEquals(listOf("/scheme"),commands)
                assertTrue(draft.isEmpty())
            }
        }
    }

    @Test fun projectToolsReturnWithoutConsumingDraftAndSelectionCanBeRemoved(){
        val question="解释这段代码"
        draft=question
        show(global=false,dark=false).use {
            openMenu()
            ui.onNodeWithText("添加文件夹").assertDoesNotExist()
            node(hasText("项目文件")).assertExists()
            node(hasText("从工作区选择")).assertIsDisplayed()
            capture("project")
            node(hasText("项目文件")).performClick()
            node(hasText("src/Gallery.kt")).assertIsDisplayed()
            node(hasContentDescription("返回上下文与操作")).performClick()
            node(hasText("工具")).performClick()
            val back=node(hasContentDescription("返回上下文与操作"))
            capture("tools")
            back.performClick()
            node(hasText("编辑器选区")).performClick()
            val remove=node(hasContentDescription("移除附件 "+selection.label))
            ui.runOnIdle {assertEquals(listOf(selection),code);assertEquals(question,draft)}
            remove.performClick()
            ui.runOnIdle {assertTrue(code.isEmpty());assertEquals(question,draft)}
        }
    }

    @Test fun globalPickersOnlyAttachTheirOwnDataAndAllowIndividualRemoval(){
        show(global=true,dark=true).use {
            openMenu()
            node(hasText("添加文件夹")).assertIsDisplayed()
            listOf("项目文件","当前文件","编辑器选区").forEach {ui.onNodeWithText(it).assertDoesNotExist()}
            node(hasText("从工作区选择")).assertIsDisplayed()
            ui.onNodeWithText("变更监控").assertDoesNotExist()
            capture("global")
            ui.onNodeWithText("添加文件夹").performClick()
            ui.waitUntil(6000){folder==reference}
            openMenu()
            ui.onNodeWithText("添加附件").performClick()
            ui.waitUntil(6000){files==listOf(brief,notes)}
            // A new batch auto-scrolls to its last chip. Bring the first
            // attachment back into the viewport, even on a narrow phone.
            node(hasContentDescription("已添加的附件")).performScrollToIndex(0)
            capture("draft")
            node(hasContentDescription("移除文件夹附件 "+reference.name)).performClick()
            ui.runOnIdle {assertNull(folder);assertEquals(listOf(brief,notes),files)}
            node(hasContentDescription("已添加的附件")).performScrollToIndex(0)
            node(hasContentDescription("移除设备附件 "+brief.name)).performClick()
            ui.runOnIdle {assertEquals(listOf(notes),files)}
            node(hasContentDescription("移除设备附件 "+notes.name)).performClick()
            ui.runOnIdle {assertTrue(files.isEmpty())}
        }
    }

    @Test fun longSentFileExpandsAndCollapsesAt320DpWithLargeText(){
        val name="移动端相册项目交互规范与无障碍设计验收记录-2026-最终稿.pdf"
        val receipt=AttachmentReceipt(listOf(SentFile(name,"application/pdf",683412),
            SentFile(reference.name,"folder")),false)
        receipt.save(timeline.prefs,timeline.thread,0)
        val transcript="你 · 请对照资料检查交互规范。"+receipt.suffix
        show(global=true,dark=true,narrow=true,transcript=transcript).use {
            val collapsed=SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"已收起")
            val expanded=SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"已展开")
            val card=node(hasText(name))
            card.assertIsDisplayed().assert(collapsed)
            capture("narrow")
            card.performClick()
            node(hasText(name) and expanded).assertIsDisplayed()
            capture("expanded")
            card.performClick()
            node(hasText(name) and collapsed).assertIsDisplayed()
        }
    }
}
