package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class WorkspaceFilesPageTest {
    @get:Rule val ui=createEmptyComposeRule()

    @Test fun tapOpensSourceAndExplainsNonEditableEntries(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val ws=Workspace(context,id)
        val opened=AtomicReference<Pair<String,String>?>()
        try {
            ws.write("Example.kt","val n = 1")
            ws.file("Data.bin").writeBytes(byteArrayOf(1,0,2))
            ws.file("Invalid.txt").writeBytes(byteArrayOf(-1))
            ws.file("Large.txt").writeBytes(ByteArray(2*1024*1024+1))
            ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
                .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
                scenario.onActivity {activity->activity.setContent {
                    AideTheme(ws.preferences,false){
                        WorkspaceFilesPage(ws,"","",0,false,goTo={},open={path,text->opened.set(path to text)},
                            create={},changed={_,_->},editor={})
                    }
                }}
                fun waitFor(text:String){
                    ui.waitUntil(5000){ui.onAllNodesWithText(text,substring=true).fetchSemanticsNodes().isNotEmpty()}
                }
                waitFor("Example.kt")
                ui.onNodeWithText("Example.kt").performClick()
                ui.waitUntil(5000){opened.get()!=null}
                assertEquals("Example.kt" to "val n = 1",opened.getAndSet(null))
                ui.onNodeWithText("条目详情").assertDoesNotExist()
                for((file,reason) in listOf("Data.bin" to "二进制文件","Invalid.txt" to "UTF-8","Large.txt" to "2 MB")){
                    ui.onNodeWithText(file).performClick()
                    waitFor(reason)
                    waitFor("修改时间")
                    ui.onNodeWithText("打开编辑器").assertDoesNotExist()
                    ui.onNodeWithText("关闭").performClick()
                    ui.waitUntil(5000){ui.onAllNodesWithText("条目详情").fetchSemanticsNodes().isEmpty()}
                }
                assertNull(opened.get())
                ui.onNodeWithContentDescription("条目操作 Example.kt").performClick()
                waitFor("详细信息")
                ui.onNodeWithText("详细信息").performClick()
                waitFor("修改时间")
                ui.waitUntil(5000){ui.onAllNodesWithText("详细信息").fetchSemanticsNodes().isEmpty()}
                ui.onNodeWithText("打开编辑器").performClick()
                ui.waitUntil(5000){opened.get()!=null}
                assertEquals("Example.kt" to "val n = 1",opened.get())
            }
        } finally {
            ws.root.deleteRecursively()
            privateProjectDir(context,id).deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(context).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    @Test fun diffParksGitForQuickReturnAndReleasesItForLongReads(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val target=androidx.compose.runtime.mutableStateOf("Git")
        var enters=0
        var leaves=0
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            scenario.onActivity {activity->activity.setContent {
                WorkspacePageSwap(target.value,true,androidx.compose.ui.Modifier,false){page->
                    if(page=="Git")androidx.compose.runtime.DisposableEffect(Unit){
                        enters++
                        onDispose {leaves++}
                    }
                    androidx.compose.material3.Text("列表 "+page)
                }
            }}
            fun show(page:String){
                ui.runOnIdle {target.value=page}
                ui.waitForIdle()
                ui.onNodeWithText("列表 "+page).assertIsDisplayed()
            }
            show("Git")
            show("差异")
            ui.onNodeWithText("列表 Git").assertDoesNotExist()
            show("Git")
            assertEquals(1,enters)
            assertEquals(0,leaves)
            show("差异")
            ui.mainClock.advanceTimeBy(13000)
            ui.waitForIdle()
            assertEquals(1,leaves)
            show("Git")
            assertEquals(2,enters)
        }
    }

    @Test fun treeBranchesAreIndependentAndSearchRestoresTheirState(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val ws=Workspace(context,id)
        val opened=AtomicReference<String?>(null)
        val directory=androidx.compose.runtime.mutableStateOf("")
        val tree=ProjectTreeState()
        try {
            ws.write("sources/app/Test.kt","val n = 1")
            ws.write("notes/one.md","hello")
            ws.write("Root.txt","root")
            ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
                .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
                scenario.onActivity {activity->activity.setContent {
                    AideTheme(ws.preferences,false){
                        WorkspaceFilesPage(ws,"",directory.value,0,false,goTo={directory.value=it},
                            open={path,_->opened.set(path)},create={},changed={_,_->},editor={},tree=tree)
                    }
                }}
                fun row(name:String):SemanticsNodeInteraction {
                    val rows=ui.onAllNodesWithContentDescription("条目操作 "+name)
                    ui.waitUntil(6000){rows.fetchSemanticsNodes().isNotEmpty()}
                    ui.waitForIdle()
                    return ui.onAllNodes(hasClickAction() and hasText(name)).onLast()
                }
                fun gone(name:String){
                    ui.waitUntil(5000){ui.onAllNodesWithContentDescription("条目操作 "+name).fetchSemanticsNodes().isEmpty()}
                }
                row("sources").performClick()
                row("app").performClick()
                row("Test.kt").assertIsDisplayed()
                row("notes").performClick()
                row("one.md").assertIsDisplayed()
                row("sources").performClick()
                gone("Test.kt")
                row("Root.txt").assertIsDisplayed()
                row("one.md").assertIsDisplayed()
                row("sources").performClick()
                row("Test.kt").performClick()
                ui.waitUntil(5000){opened.get()=="sources/app/Test.kt"}
                ui.onNode(hasContentDescription("搜索项目文件") and hasClickAction() and !hasSetTextAction()).performClick()
                ui.onNode(hasSetTextAction()).performTextInput("one.md")
                gone("Root.txt")
                row("one.md").assertIsDisplayed()
                ui.onNode(hasContentDescription("搜索项目文件") and hasClickAction() and !hasSetTextAction()).performClick()
                row("Test.kt").assertIsDisplayed()
            }
        }finally{
            ws.root.deleteRecursively()
            privateProjectDir(context,id).deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(context).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }
}
