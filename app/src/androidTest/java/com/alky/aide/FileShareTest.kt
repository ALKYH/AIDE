package com.alky.aide

import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.content.ContentValues
import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class FileShareTest {
    @get:Rule val ui=createEmptyComposeRule()
    @Test fun shortcutSelectsWithoutRunningAndShareReplacesTimer(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("shortcutProbe")=="yes")
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val shelf=FlowShelf(app,"default")
        check(!shelf.chat.contains("url") && shelf.ids().isEmpty())
        app.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        val first=shelf.create(FlowSpec("目标流程",listOf(FlowNode(prompt="查看助手能力"))))
        val other=shelf.create(FlowSpec("另一流程",listOf(FlowNode(prompt="概览当前工作区"))))
        val rule=FlowSchedule("interval",interval=30)
        shelf.save(checkNotNull(shelf.get(first)).copy(schedule=rule))
        FlowAlarms.sync(app,"default",first,rule)
        shelf.select(other)
        assertEquals(other,shelf.store.getString("selected",null))
        fun tap(m:SemanticsMatcher){
            val nodes=ui.onAllNodes(m)
            ui.waitUntil(15000){nodes.fetchSemanticsNodes().isNotEmpty()}
            nodes.onFirst().performClick()
            ui.waitForIdle()
        }
        try{
            val intent=Intent(app,Studio::class.java).setAction(quickFlowAction)
                .putExtra("workflow","default/"+first).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<Studio>(intent).use {
                tap(hasContentDescription("触发方式"))
                assertEquals(first,shelf.store.getString("selected",null))
                tap(hasText("文件"))
                tap(hasText("分享"))
                tap(hasText("保存"))
                ui.waitUntil(10000){shelf.get(first)?.schedule?.kind=="share"}
                assertNull(shelf.get(first)?.report)
                assertTrue(app.getSystemService(android.app.job.JobScheduler::class.java).allPendingJobs.none {
                    it.extras.getString("flow").orEmpty().endsWith("."+first)
                })
            }
        }finally{
            FlowAlarms.sync(app,"default",first,FlowSchedule())
            shelf.delete(first)
            shelf.delete(other)
        }
    }

    @Test fun mediaShareRunsOnlyAfterSelection(){
        assumeTrue(Build.HARDWARE=="ranchu" && Build.VERSION.SDK_INT>=29 &&
            InstrumentationRegistry.getArguments().getString("shareProbe")=="yes")
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val shelf=FlowShelf(app,"default")
        check(!shelf.chat.contains("url") && shelf.ids().isEmpty())
        app.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        app.getSharedPreferences("studio",0).edit().putString("pythonEngine","CPython").commit()
        val resolver=app.contentResolver
        val uri=checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,"input.txt")
            put(MediaStore.MediaColumns.MIME_TYPE,"text/plain")
        }))
        val id=shelf.create(FlowSpec("读取附件",listOf(FlowNode(prompt="/python import os; print(open('/input/'+os.listdir('/input')[0]).read())"))))
        val flow=checkNotNull(shelf.get(id))
        shelf.save(flow.copy(schedule=FlowSchedule("share")))
        try{
            resolver.openOutputStream(uri)!!.use {it.write("real-share-data".toByteArray())}
            app.grantUriPermission(app.packageName,uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val intent=Intent(app,Studio::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ActivityScenario.launch<Studio>(intent).use {
                val action=hasText("运行 · 读取附件")
                ui.waitUntil(20000){ui.onAllNodes(action).fetchSemanticsNodes().isNotEmpty()}
                assertNull(shelf.get(id)?.report)
                ui.onNode(action).performClick()
                ui.waitUntil(40000){
                    val allow=ui.onAllNodes(hasText("仅允许这次"))
                    if(allow.fetchSemanticsNodes().isNotEmpty())allow.onFirst().performClick()
                    shelf.get(id)?.report?.state in setOf("success","failed","stopped")
                }
                assertEquals(shelf.text(flow.thread),"success",shelf.get(id)?.report?.state)
                assertTrue(shelf.text(flow.thread),shelf.text(flow.thread).contains("real-share-data"))
            }
        }finally{resolver.delete(uri,null,null);shelf.delete(id)}
    }
}
