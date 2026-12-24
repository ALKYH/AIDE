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
}
