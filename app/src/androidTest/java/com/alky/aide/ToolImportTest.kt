package com.alky.aide

import com.alky.aide.engine.TaskStage

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Disposable emulator only. This exercises the exact review ticket used by settings. */
class ToolImportTest {
    @Test fun importReviewIsolationAndDispatch()=runBlocking<Unit>{
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("packageProbe")=="yes")
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val settings=ctx.getSharedPreferences("studio",0)
        val keys=listOf(ToolReviewPolicy.key,"pythonTimeout","agentDeniedTools")
        val prefs=keys.associateWith {settings.getString(it,null)}
        val project=UUID.randomUUID().toString()
        val gate=ToolReviewGate(settings)
        val engine=AgentPython(ctx,project)
        val action=PythonAction("probe","测试参数","""
            def run(args):
                with open('transient','w') as f:
                    f.write('test')
                return args['n'] * 2
        """.trimIndent(),"""{"n":5}""")
        val pkg=PythonToolPackage(action,permissions=emptySet(),requirements="not_installed==0.1",
            fixtures=mapOf("next" to """{"n":13}"""))
        val imported=ToolArchive.parse(ToolArchive.export(pkg).inputStream())
        suspend fun approve(item:PythonToolPackage)=ToolPackageTrial.approved(ctx,project,gate,null,item,true)
        try{
            settings.edit().putString("pythonTimeout","30").commit()
            engine.storage {it.setEnvironment("EXAMPLE=private")}
            val deny=ToolReviewPolicy(tools=mapOf(registerPythonTool to ToolRule.Block)).encode()
            settings.edit().putString(ToolReviewPolicy.key,deny).commit()
            assertTrue(runCatching {approve(imported)}.isFailure)
            settings.edit().remove(ToolReviewPolicy.key).commit()
            assertTrue(runCatching{approve(imported.copy(fixtures=mapOf("failed" to "{}")))}.isFailure)
            assertTrue(engine.storage {it.tools()}.isEmpty())
            val ticket=approve(imported)
            assertTrue(ticket.output.contains("10"))
            assertTrue(ticket.output.contains("26"))
            assertTrue(engine.storage {it.tools()}.isEmpty())
            assertEquals(0,engine.storage{it.read().length()})
            settings.edit().putString("agentDeniedTools",registerPythonTool).commit()
            assertTrue(runCatching {ticket.commit()}.isFailure)
            settings.edit().remove("agentDeniedTools").commit()
            ticket.commit()
            assertTrue(runCatching {ticket.commit()}.isFailure)
            val current=engine.storage {it.versions().single()}
            assertEquals(pkg,current.current)
            val trial=ToolPackageTrial.approved(ctx,project,gate,current,
                imported.copy(action=action.copy(sample="""{"n":123}"""),fixtures=emptyMap()),false)
            assertTrue(trial.output.contains("246"))
            assertTrue(runCatching{trial.commit()}.isFailure)
            val args=JSONObject().put("name",action.name).put("input","""{"n":21}""")
            val output=engine.dispatch(callPythonTool,args){true}
            assertEquals("42",output.trim())
            assertEquals(0,engine.storage {it.read().length()})
            assertEquals("EXAMPLE=private",engine.storage {it.environmentText()})
            assertEquals(current,engine.storage {it.versions().single()})
            // A manual command is cancellable from the common history, independently
            // of the settings page coroutine and other model or tool executions.
            val started=CompletableDeferred<String>()
            val pending=launch {
                RuntimeRegistry.manual(ctx,project,pythonTool,"隔离取消测试"){
                    val active=RuntimeRegistry.active.value.single {it.project==project}
                    started.complete(active.taskId)
                    awaitCancellation()
                }
            }
            withTimeout(10000){
                val id=started.await()
                assertEquals(TaskStage.Running,TaskLedger.current(id)?.stage)
                TaskLedger.cancel(id)
                pending.join()
                assertTrue(pending.isCancelled)
                assertTrue(RuntimeRegistry.active.value.none {it.taskId==id})
                assertEquals(TaskStage.Cancelled,TaskLedger.history(ctx,project).single {it.context.taskId==id}.stage)
            }
        }finally{
            val edit=settings.edit()
            for((key,value) in prefs)edit.putString(key,value)
            edit.commit()
            engine.storage {it.clear(false)}
        }
    }
}
