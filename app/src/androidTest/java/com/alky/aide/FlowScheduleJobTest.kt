package com.alky.aide

import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.app.job.JobScheduler
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Run only on a disposable, offline emulator. Uses a dedicated project and no model credentials. */
class FlowScheduleJobTest {
    private fun assertLocalizedHelp(context:android.content.Context,response:String){
        val language=AppLanguages.selection(context).substringBefore('-')
        if(language.isNotEmpty())assertEquals(language,AppLanguages.current().configuration.locales[0].language)
        assertTrue(response.contains(uiString(R.string.chat_local_help)))
    }
    @Test fun currentForegroundThreadUsesOrdinaryAssistantTools(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("scheduleProbe")=="yes")
        val test=InstrumentationRegistry.getInstrumentation()
        val context=test.targetContext
        val shelf=FlowShelf(context,"default")
        check(!shelf.chat.contains("url") && !shelf.chat.contains("chat") && shelf.ids().isEmpty())
        val bound=InstrumentationRegistry.getArguments().getString("bound")=="yes"
        val id=shelf.create(FlowSpec("本地概览",listOf(FlowNode(prompt=overviewPrompt))),if(bound)"first" else null)
        val thread=checkNotNull(shelf.get(id)).thread
        val rule=FlowSchedule("interval",interval=30)
        shelf.save(checkNotNull(shelf.get(id)).copy(schedule=rule))
        if(bound)shelf.append(thread,"你 · 保留原始对话") else shelf.activate(id,"")
        context.getSharedPreferences("first-run",0).edit().putBoolean("complete",true).commit()
        try{
            androidx.test.core.app.ActivityScenario.launch<Studio>(
                android.content.Intent(context,Studio::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            ).use {
                fun await(label:String,condition:()->Boolean) {
                    val end=SystemClock.elapsedRealtime()+18000
                    do{
                        var ok=false
                        test.runOnMainSync {ok=condition()}
                        if(ok)return
                        SystemClock.sleep(100)
                    }while(SystemClock.elapsedRealtime()<end)
                    fail(label)
                }
                await("The workflow chat did not open"){FlowChatGate.host?.visible?.invoke(thread)==true}
                FlowAlarms.sync(context,"default",id,rule)
                val job=context.getSystemService(JobScheduler::class.java).allPendingJobs.single {
                    it.service.className==FlowJobService::class.java.name && it.extras.getString("flow").orEmpty().endsWith(".$id")
                }
                ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(
                    "cmd jobscheduler run -f "+context.packageName+" "+job.id)).use { it.readBytes() }
                await("Timed assistant did not finish"){shelf.get(id)?.report?.state in setOf("success","failed","stopped")}
                assertEquals("success",shelf.get(id)?.report?.state)
                assertTrue(shelf.text(thread).contains("README.md"))
                if(bound){
                    assertEquals("",shelf.text(id))
                    assertTrue(shelf.text(thread).startsWith("你 · 保留原始对话"))
                }
                assertTrue(shelf.chat.all.keys.any {it.startsWith("call.")})
            }
        }finally{FlowAlarms.sync(context,"default",id,FlowSchedule());shelf.delete(id)}
    }

    @Test fun fileProbeOnlyFiresOnChange(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("fileProbe")=="yes")
        val test=InstrumentationRegistry.getInstrumentation()
        val context=test.targetContext
        val project=UUID.randomUUID().toString()
        val ws=Workspace(context,project)
        val shelf=FlowShelf(context,project)
        check(!shelf.chat.contains("url") && shelf.ids().isEmpty())
        val id=shelf.create(FlowSpec("文件测试",listOf(FlowNode(prompt="查看助手能力"))))
        val plan=FlowSchedule("file",interval=15,watch="data.txt")
        fun job()=context.getSystemService(JobScheduler::class.java).allPendingJobs.singleOrNull {
            it.service.className==FlowJobService::class.java.name && it.extras.getString("flow").orEmpty().endsWith(".$id")
        }?.id
        fun poll(){
            val before=checkNotNull(job())
            ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(
                "cmd jobscheduler run -f "+context.packageName+" "+before)).use {it.readBytes()}
            val deadline=SystemClock.elapsedRealtime()+20_000L
            while(SystemClock.elapsedRealtime()<deadline){
                if(job()?.let {it!=before}==true)return
                SystemClock.sleep(100)
            }
            fail("watch did not rearm")
        }
        try {
            ws.write(plan.watch,"initial")
            shelf.save(checkNotNull(shelf.get(id)).copy(schedule=plan))
            FlowAlarms.sync(context,project,id,plan)
            poll()
            assertNull(shelf.get(id)?.report)
            ws.write(plan.watch,"changed file")
            poll()
            assertEquals("success",shelf.get(id)?.report?.state)
            val result=shelf.text(id)
            assertLocalizedHelp(context,result)
            poll()
            assertEquals(result,shelf.text(id))
        }finally{
            FlowAlarms.sync(context,project,id,FlowSchedule())
            shelf.delete(id)
            ws.file(plan.watch).delete()
        }
    }

    @Test fun persistedRuleDeliversIntoItsThreadAndRearms(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("scheduleProbe")=="yes")
        val test=InstrumentationRegistry.getInstrumentation()
        val context=test.targetContext
        val settings=context.getSharedPreferences("studio",0)
        check(!settings.contains("url") && settings.getString("chatModel",offlineModel)==offlineModel)
        val scheduler=checkNotNull(context.getSystemService(JobScheduler::class.java))
        val project=UUID.randomUUID().toString()
        val shelf=FlowShelf(context,project)
        val id=shelf.create(FlowSpec("定时测试",listOf(FlowNode(prompt="查看助手能力"))))
        fun jobs()=scheduler.allPendingJobs.filter {
            it.service.className==FlowJobService::class.java.name && it.extras.getString("flow").orEmpty().endsWith(".$id")
        }
        fun change(plan:FlowSchedule) {
            shelf.save(checkNotNull(shelf.get(id)).copy(schedule=plan))
            FlowAlarms.sync(context,project,id,plan)
        }
        try {
            val initial=FlowSchedule("interval",interval=60)
            change(initial)
            val first=jobs().single()
            assertTrue(first.isPersisted)
            FlowAlarms.sync(context,project,id,initial)
            assertEquals(first.id,jobs().single().id)
            change(initial.copy(interval=30))
            val second=jobs().single()
            assertNotEquals(first.id,second.id)
            val command="cmd jobscheduler run -f ${context.packageName} ${second.id}"
            val output=ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(command))
                .bufferedReader().use { it.readText() }
            val deadline=SystemClock.elapsedRealtime()+30_000L
            while(SystemClock.elapsedRealtime()<deadline){
                if(jobs().singleOrNull()?.let {it.id!=second.id}==true)break
                SystemClock.sleep(100)
            }
            val report=checkNotNull(shelf.get(id)?.report){"Job did not deliver: $output"}
            assertEquals("success",report.state)
            assertTrue(report.timed)
            assertEquals(1,report.sent)
            assertLocalizedHelp(context,shelf.text(id))
            assertNotEquals(second.id,jobs().single().id)
            change(FlowSchedule())
            assertTrue(jobs().isEmpty())
        } finally {
            FlowAlarms.sync(context,project,id,FlowSchedule())
            context.deleteSharedPreferences("workflows.$project")
            context.deleteSharedPreferences(projectPrefs(project))
        }
    }
}
