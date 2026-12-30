package com.alky.aide

import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.app.job.JobScheduler
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.Socket
import java.util.UUID

/** Use -e eventProbe yes on an isolated, clean Android emulator. No credentials or network services. */
class FlowEventJobTest {
    private val test=InstrumentationRegistry.getInstrumentation()
    private val app=test.targetContext
    private val scheduler=app.getSystemService(JobScheduler::class.java)
    private val project=UUID.randomUUID().toString()
    private val shelf=FlowShelf(app,project)
    private lateinit var id:String
    private fun fixture(action:(Workspace)->Unit){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("eventProbe")=="yes")
        val settings=app.getSharedPreferences("studio",0)
        check(!settings.contains("url") && settings.getString("chatModel",offlineModel)==offlineModel)
        check(!shelf.chat.contains("url") && shelf.ids().isEmpty())
        val root=privateProjectDir(app,project)
        val location=root.resolve("workspace")
        check(location.mkdirs())
        check(WorkspaceStorage.prefs(app).edit().putString("root.$project",location.path).commit())
        val ws=Workspace(app,project)
        id=shelf.create(FlowSpec("自动化检查",listOf(FlowNode(prompt="查看助手能力"))))
        try {action(ws)}finally{
            FlowAlarms.sync(app,project,id,FlowSchedule())
            shelf.delete(id)
            app.deleteSharedPreferences("workflows.$project")
            app.deleteSharedPreferences(projectPrefs(project))
            WorkspaceStorage.prefs(app).edit().remove("root.$project").remove("mode.$project").remove("opened.$project").commit()
            root.deleteRecursively()
        }
    }

    private fun rule(plan:FlowSchedule){
        shelf.save(checkNotNull(shelf.get(id)).copy(schedule=plan,report=null))
        FlowAlarms.sync(app,project,id,plan)
    }
    private fun job()=scheduler.allPendingJobs.singleOrNull {
        it.service.className==FlowJobService::class.java.name && it.extras.getString("flow").orEmpty().endsWith(".$id")
    }?.id
    private fun await(label:String,ready:()->Boolean){
        val end=SystemClock.elapsedRealtime()+20.seconds.inWholeMilliseconds
        while(SystemClock.elapsedRealtime()<end){if(ready())return;SystemClock.sleep(80)}
        fail(label+" "+shelf.get(id)?.report)
    }
    private fun deliver(passive:Boolean=false){
        await("No event job"){job()!=null || passive && shelf.get(id)?.report?.state=="success"}
        val before=job()
        if(before!=null){
            ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(
                "cmd jobscheduler run -f "+app.packageName+" "+before)).use {it.readBytes()}
        }
        await("No workflow reply"){shelf.get(id)?.report?.state=="success" &&
            if(passive)job()==null else job()?.let {it!=before}==true}
    }

    @Test fun chatSubscriptionFiltersProjectThreadAndTurnThenSuppressesReplay()=fixture {
        rule(FlowSchedule("chat",event="tool_failed",source="first"))
        assertNull(job())
        assertEquals(0,FlowAlarms.signal(app,"chat","tool_failed","test",project,id))
        assertEquals(0,FlowAlarms.signal(app,"chat","success","test",project,"first"))
        FlowTriggers.conversation(app,project,"first","turn","tool_failed")
        deliver(passive=true)
        val prior=shelf.text(id)
        assertTrue(prior.contains(uiString(R.string.chat_local_help)))
        assertEquals(1,FlowAlarms.signal(app,"chat","tool_failed","turn",project,"first"))
        assertNull(job())
        FlowAlarms.restore(app)
        assertNull(job())
        assertEquals(prior,shelf.text(id))
    }

    @Test fun intentRequiresCurrentSecretAndDeduplicates()=fixture {
        rule(FlowSchedule("hook",event="intent"))
        val key=FlowAlarms.secret(app,project,id)
        assertEquals(64,key.length)
        assertFalse(FlowTriggers.external(app,"intent","0".repeat(64),"n1"))
        assertNull(job())
        app.sendBroadcast(Intent(app,WorkflowSignalReceiver::class.java).setAction(triggerAction)
            .putExtra("token",key).putExtra("event","n1").putExtra("prompt","do not run this"))
        deliver(passive=true)
        assertFalse(shelf.text(id).contains("do not run this"))
        assertTrue(FlowTriggers.external(app,"intent",key,"n1"))
        assertNull(job())
        rule(FlowSchedule())
        assertEquals("",FlowAlarms.secret(app,project,id))
        assertFalse(FlowTriggers.external(app,"intent",key,"n2"))
    }

    @Test fun externalReceiverFollowsSubscriptionsAndRevokesStaleRules()=fixture {
        val receiver=android.content.ComponentName(app,WorkflowSignalReceiver::class.java)
        fun enabled()=app.packageManager.getComponentEnabledSetting(receiver)==
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        assertFalse(enabled())
        val schedule=FlowSchedule("hook",event="intent")
        rule(schedule)
        assertTrue(enabled())
        val other=shelf.create(FlowSpec("另一个流程",listOf(FlowNode(prompt="查看助手能力"))))
        try{
            shelf.save(checkNotNull(shelf.get(other)).copy(schedule=schedule))
            FlowAlarms.sync(app,project,other,schedule)
            val secret=FlowAlarms.secret(app,project,other)
            assertEquals(2,FlowAlarms.status(app,project).waitingForEvent)
            assertEquals(0,FlowAlarms.status(app,project).scheduled)
            rule(FlowSchedule())
            assertEquals(1,FlowAlarms.status(app,project).waitingForEvent)
            assertTrue(enabled())
            // Simulate a process stop between the two persisted records.
            shelf.save(checkNotNull(shelf.get(other)).copy(schedule=FlowSchedule()))
            assertFalse(FlowTriggers.external(app,"intent",secret,"stale"))
            FlowAlarms.restore(app)
            assertFalse(enabled())
            assertEquals(0,FlowAlarms.status(app,project).waitingForEvent)
            assertEquals("",FlowAlarms.secret(app,project,other))
        }finally{
            FlowAlarms.sync(app,project,other,FlowSchedule())
            shelf.delete(other)
        }
    }

    @Test fun authenticatedLoopbackDebouncesBeforeDispatch()=fixture {
        rule(FlowSchedule("hook",event="webhook"))
        val key=FlowAlarms.secret(app,project,id)
        val event=(System.currentTimeMillis()/1000).toString()+":"+UUID.randomUUID()
        fun send(token:String):String=Socket("127.0.0.1",flowWebhookPort).use {socket->
            socket.soTimeout=4000
            val header="POST /trigger HTTP/1.1\r\nHost: 127.0.0.1:$flowWebhookPort\r\nContent-Length: 0\r\n"+
                "X-AIDE-Event: $event\r\nX-AIDE-Signature: "+webhookSignature(token,event)+"\r\n\r\n"
            socket.getOutputStream().write(header.toByteArray())
            socket.getInputStream().bufferedReader().readLine()
        }
        FlowLoopback(app).use {server->
            server.start()
            await("Webhook unavailable"){webhookReady.value}
            assertTrue(send("b".repeat(64)).contains("403"))
            assertNull(job())
            assertTrue(send(key).contains("202"))
            deliver(passive=true)
            assertTrue(send(key).contains("202"))
            assertNull(job())
        }
        assertFalse(webhookReady.value)
    }

    @Test fun passiveBluetoothRegistrationAndPowerSamplingAreOptIn()=fixture {
        val receiver=android.content.ComponentName(app,WorkflowBluetoothReceiver::class.java)
        val manager=app.packageManager
        val enabled=android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        rule(FlowSchedule("device",event="bluetooth"))
        assertEquals(enabled,manager.getComponentEnabledSetting(receiver))
        assertNull(job())
        rule(FlowSchedule("device",event="charge",interval=15))
        assertNotEquals(enabled,manager.getComponentEnabledSetting(receiver))
        val old=checkNotNull(job())
        FlowAlarms.refreshDevice(app,false)
        assertEquals(old,job())
        FlowAlarms.refreshDevice(app,true)
        assertNotEquals(old,checkNotNull(job()))
        assertNull(shelf.get(id)?.report)
        rule(FlowSchedule())
        assertNull(job())
    }

    @Test fun gitBranchesIndexAndWorktreeHaveIndependentSignals()=fixture {ws->
        val git=ProjectGit(ws)
        ws.write("readme.md","initial")
        git.useRepo {
            it.add().addFilepattern("readme.md").call()
            it.commit().setMessage("fixture").setAuthor("AIDE","fixture@example.org")
                .setCommitter("AIDE","fixture@example.org").call()
        }
        fun sample(type:String)=FlowSchedule("git",event=type).sample(app,project)
        val commit=sample("commit")
        val branch=sample("branch")
        val unchanged=sample("changes")
        git.checkout("feature",true)
        assertNotEquals(branch,sample("branch"))
        assertEquals(commit,sample("commit"))
        assertEquals(unchanged,sample("changes"))
        ws.write("readme.md","a new version")
        val modified=sample("changes")
        assertNotEquals(unchanged,modified)
        git.useRepo {it.add().addFilepattern("readme.md").call()}
        assertNotEquals(modified,sample("changes"))
        assertEquals(commit,sample("commit"))
        val link=java.io.File(ws.root,"alias").toPath()
        java.nio.file.Files.createSymbolicLink(link,ws.file("readme.md").toPath())
        try {
            assertThrows(IllegalArgumentException::class.java){FlowSchedule("file",watch="alias").sample(app,project)}
        }finally{java.nio.file.Files.delete(link)}
        assertNull(job())
    }

    @Test fun gitHeadDirectoryDeleteAndSharedTextReachRealProviders()=fixture {ws->
        ws.write("data/a.txt","source")
        rule(FlowSchedule("directory",interval=15,watch="data",event="deleted"))
        check(ws.file("data/a.txt").delete())
        deliver()
        val git=ProjectGit(ws)
        git.useRepo {it.repository.fullBranch}
        rule(FlowSchedule("git",interval=15,event="commit"))
        ws.write("notes.txt","commit me")
        git.useRepo {
            it.add().addFilepattern("notes.txt").call()
            it.commit().setMessage("fixture").setAuthor("AIDE","fixture@example.org")
                .setCommitter("AIDE","fixture@example.org").call()
        }
        deliver()
        runBlocking {
            withSharedText(app,"/python should stay inert"){files->
                val shared=prepareDeviceUpload(app,files,false,true,true)
                assertEquals("/python should stay inert",shared.inputs.getValue("share.txt").decodeToString())
            }
        }
    }
}
