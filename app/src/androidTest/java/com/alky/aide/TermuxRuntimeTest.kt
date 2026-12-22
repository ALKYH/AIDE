package com.alky.aide

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class TermuxRuntimeTest {
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun apkProvidesMatchingExecutable(){
        val pack=TermuxRuntime.pack(ctx) ?: return
        val bash=File(ctx.applicationInfo.nativeLibraryDir,"libaidebash.so")
        assertTrue("Missing executable: "+bash,TermuxRuntime.supported(ctx))
        assertTrue("Bash digest changed",pack.bash.matches(bash))
    }

    // Opt-in only on a clean emulator. Put the official archive in cache/termux.zip first.
    @Test fun deployAndRunBashInProject()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("termuxRuntime")=="1")
        val archive=File(ctx.cacheDir,"termux.zip")
        assertTrue("Missing archive",archive.isFile)
        val id=java.util.UUID.randomUUID().toString()
        val project=privateProjectDir(ctx,id)
        check(File(project,"workspace").mkdirs())
        try{
            verifyShell(Workspace(ctx,id),archive)
        }finally {
            project.deleteRecursively()
            File(ctx.cacheDir,"builds/$id").deleteRecursively()
            File(ctx.filesDir,"releases/$id").deleteRecursively()
            ctx.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(ctx).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").apply()
        }
    }
    private suspend fun verifyShell(ws:Workspace,archive:File)=coroutineScope {
        val runtime=TermuxRuntime
        if(!runtime.installed(ctx)){
            val bad=File(ctx.cacheDir,"bad-termux.zip")
            bad.writeText("invalid zip")
            try{
                assertTrue(runCatching {runtime.prepare(ctx,Uri.fromFile(bad)).await()}.isFailure)
                assertFalse(runtime.installed(ctx))
            } finally {bad.delete()}
        }
        runtime.prepare(ctx,Uri.fromFile(archive)).await()
        assertTrue(runtime.installed(ctx))
        val gate=ToolReviewGate(ws.preferences)
        gate.select(ExecutionAccess.Auto)
        suspend fun reviewed(command:String):String? {
            val args=org.json.JSONObject().put("command",command)
            if(!gate.allow("terminal_command",args))return null
            return runtime.execute(ws,command)
        }
        assertTrue(reviewed("pwd").orEmpty().contains(ws.root.canonicalPath))
        val marker=File(ws.root,"approval-check")
        val write="echo reviewed > approval-check"
        val request=async {reviewed(write)}
        withTimeout(4000){while(gate.pending==null)delay(30)}
        assertFalse(marker.exists())
        checkNotNull(gate.pending).answer.complete(ReviewChoice.Reject)
        assertNull(request.await())
        assertFalse(marker.exists())
        gate.select(ExecutionAccess.Full)
        assertTrue(reviewed(write).orEmpty().startsWith("退出码 0"))
        assertEquals("reviewed",marker.readText().trim())
        gate.leaveFull()
        val result=runtime.execute(ws,"a=(AIDE Bash); printf '%s %s\\n' \"\${a[0]}\" \"\${a[1]}\"; pwd; /system/bin/echo hello; exit 3")
        assertTrue(result,result.startsWith("退出码 3\nAIDE Bash\n"))
        assertTrue(result,result.contains(ws.root.canonicalPath))
        assertTrue(result,result.endsWith("hello"))
        assertTrue(runtime.execute(ws,"printf '%080000d' 1").endsWith("输出已截断"))
        val started=File(ws.root,"sleep-started")
        val leaked=File(ws.root,"sleep-finished")
        started.delete()
        leaked.delete()
        val wait=launch(Dispatchers.IO) {
            runtime.execute(ws,"(echo ready >sleep-started; sleep 2; echo leaked >sleep-finished) & wait")
        }
        try {
            withTimeout(5000){while(!started.exists())delay(30)}
            assertNotNull(runtime.execution.value)
            wait.cancelAndJoin()
            delay(2200)
            assertNull(runtime.execution.value)
            assertFalse("取消后仍有后台命令在运行",leaked.exists())
        }finally {
            wait.cancelAndJoin()
            started.delete()
            leaked.delete()
        }
    }
}
