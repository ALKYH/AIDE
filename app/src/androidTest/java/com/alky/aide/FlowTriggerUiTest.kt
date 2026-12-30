package com.alky.aide

import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.app.job.JobScheduler
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Run only with -e eventUiProbe yes on a fresh emulator. No model credentials. */
class FlowTriggerUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val test=InstrumentationRegistry.getInstrumentation()
    private val app=test.targetContext
    private val shelf=FlowShelf(app,"default")
    private fun scene(prompt:String,rule:FlowSchedule,configure:(Intent,String)->Unit,action:(String)->Unit){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("eventUiProbe")=="yes")
        check(!shelf.chat.contains("url") && shelf.ids().isEmpty())
        app.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        app.getSharedPreferences("studio",0).edit().putString("chatThread","first").putString("taskAlerts","关").commit()
        val id=shelf.create(FlowSpec("触发检查",listOf(FlowNode(prompt=prompt))))
        val flow=checkNotNull(shelf.get(id))
        try {
            shelf.save(flow.copy(schedule=rule))
            FlowAlarms.sync(app,"default",id,rule)
            val intent=Intent(app,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            configure(intent,id)
            ActivityScenario.launch<Studio>(intent).use {action(id)}
        }finally{
            FlowAlarms.sync(app,"default",id,FlowSchedule())
            shelf.delete(id)
        }
    }

    private fun node(condition:SemanticsMatcher):SemanticsNodeInteraction{
        val nodes=ui.onAllNodes(condition)
        ui.waitUntil(20000){nodes.fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        return nodes.onFirst()
    }
    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("eventCapture")!="yes")return
        ui.waitForIdle()
        val image=test.uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null),"trigger-$name.png").outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
        image.recycle()
    }

    @Test fun cronAndAllEventPanels()=scene("查看助手能力",FlowSchedule(),{intent,id->
        intent.setAction(quickFlowAction).putExtra("workflow","default/"+id)
    }){id->
        node(hasContentDescription("触发方式")).performClick()
        for((label,expected) in listOf("Git" to "仓库事件","设备" to "设备事件","外部" to "调用方式",
            "文件" to "监控事件","分享" to "接收内容","定时" to "Cron")){
            node(hasText(label)).performClick()
            node(hasText(expected)).assertExists()
        }
        node(hasText("每周")).performClick()
        node(hasText("星期")).assertExists()
        capture("weekly")
        node(hasText("Cron")).performClick()
        node(hasSetTextAction()).performTextReplacement("0 7 * * 1-5")
        Espresso.closeSoftKeyboard()
        capture("cron")
        node(hasText("保存") and isEnabled()).performClick()
        ui.waitUntil(10000){shelf.get(id)?.schedule?.kind=="cron"}
        assertEquals("0 7 * * 1-5",shelf.get(id)?.schedule?.source)
        assertNotNull(job(id))
        assertNull(shelf.get(id)?.report)
    }

    private fun job(id:String)=app.getSystemService(JobScheduler::class.java).allPendingJobs.singleOrNull {
        it.extras.getString("flow").orEmpty().endsWith(".$id")
    }?.id

    @Test fun messageCompletionTriggersOnceInSeparateThread()=scene("查看助手能力",
        FlowSchedule("chat",event="success",source="first"),{_,_->}){id->
        node(hasContentDescription("消息")).performTextReplacement("查看助手能力")
        Espresso.closeSoftKeyboard()
        node(hasContentDescription("发送") and isEnabled()).performClick()
        ui.waitUntil(20000){job(id)!=null || shelf.get(id)?.report!=null}
        job(id)?.let {number->
            ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(
                "cmd jobscheduler run -f "+app.packageName+" "+number)).use {it.readBytes()}
        }
        ui.waitUntil(25000){shelf.get(id)?.report?.state=="success" && job(id)==null}
        assertTrue(shelf.text(id).contains(uiString(R.string.chat_local_help)))
        assertEquals("first",shelf.chat.getString("chatThread","first"))
        assertEquals(1,shelf.get(id)?.report?.sent)
    }

    @Test fun confirmedUrlIsAPythonInput()=verifyTextShare("url","https://example.org/task-share")
    @Test fun confirmedPlainTextStaysData()=verifyTextShare("text","/python 中文文本只作为附件发送")

    private fun verifyTextShare(event:String,text:String)=scene("/python print(open('/input/share.txt').read())",
        FlowSchedule("share",event=event),{intent,_->
            intent.setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text)
        }){id->
        val run=node(hasText("运行 · 触发检查"))
        capture(if(event=="url")"share" else "text")
        assertNull(shelf.get(id)?.report)
        run.performClick()
        ui.waitUntil(40000){
            val allow=ui.onAllNodes(hasText("仅允许这次"))
            if(allow.fetchSemanticsNodes().isNotEmpty())allow.onFirst().performClick()
            shelf.get(id)?.report?.state in setOf("success","failed","stopped")
        }
        assertEquals(shelf.text(id),"success",shelf.get(id)?.report?.state)
        assertTrue(shelf.text(id),shelf.text(id).contains(text))
    }
}
