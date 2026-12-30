package com.alky.aide

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class RuntimeRegistryTest {
    private val systems=RuntimeKind.entries.toSet()

    @Test fun everyRuntimeHasExactlyOneProviderAndToolDispatchIsStable(){
        val catalog=runtimeProviders()
        assertEquals(systems,catalog.map {it.kind}.toSet())
        assertEquals(systems.size,catalog.size)
        assertEquals(systems.size,systems.map {it.id}.distinct().size)
        for(kind in systems)assertEquals(kind,RuntimeKind.resolve(kind.id){error("unexpected selection")})
        assertEquals(RuntimeKind.CPYTHON,RuntimeKind.resolve("run_python"){RuntimeKind.CPYTHON})
        assertEquals(RuntimeKind.MICRO,RuntimeKind.resolve(callPythonTool){RuntimeKind.MICRO})
        assertEquals(RuntimeKind.BASH,RuntimeKind.resolve("terminal_command"){error("unused")})
        assertEquals(RuntimeKind.GRADLE,RuntimeKind.resolve("run_project_tests"){error("unused")})
        assertEquals(RuntimeKind.PHONE,RuntimeKind.resolve(phoneTool){error("unused")})
        assertEquals(RuntimeKind.SYSTEM,RuntimeKind.resolve("write_file"){error("unused")})
    }

    @Test fun nestedAndParallelRunsCancelByTaskWithoutInterruptingOtherProjects()=runBlocking {
        val tracker=RuntimeExecutions()
        fun start(id:String,project:String)=launch(start=CoroutineStart.UNDISPATCHED){
            tracker.execute(project,id,RuntimeKind.BASH,"terminal_command"){awaitCancellation()}
        }
        val outside=start("b","other")
        val one=start("a","here")
        val two=start("a","here")
        assertEquals(3,tracker.active.value.size)
        assertTrue(tracker.cancel("a"))
        one.join();two.join()
        assertTrue(one.isCancelled && two.isCancelled)
        assertTrue(outside.isActive)
        assertFalse(tracker.cancel("a"))
        assertEquals("b",tracker.active.value.single().taskId)
        outside.cancelAndJoin()
        assertTrue(tracker.active.value.isEmpty())
    }

    @Test fun failureIsTerminalAndMaintenanceDoesNotRaceAnActiveRun()=runBlocking {
        val tracker=RuntimeExecutions()
        val events=async(start=CoroutineStart.UNDISPATCHED){tracker.events.take(4).toList()}
        val kind=RuntimeKind.CODEX
        assertTrue(runCatching {
            tracker.execute("p","a",kind,"codex"){tracker.maintain(kind){fail()}}
        }.exceptionOrNull() is IllegalStateException)
        tracker.maintain(kind){
            assertTrue(runCatching {
                tracker.execute("p","b",kind,"codex"){fail()}
            }.exceptionOrNull() is IllegalStateException)
        }
        assertEquals("ok",tracker.execute("p","c",kind,"codex"){"ok"})
        assertEquals(listOf(RuntimePhase.Started,RuntimePhase.Failed,RuntimePhase.Started,RuntimePhase.Completed),
            withTimeout(2000){events.await()}.map {it.phase})
    }

    @Test fun bridgeRequiresHttpsAndRejectsUnexpectedPathsAndEmbeddedCredentials(){
        assertEquals("https://host.example/v1/",bridgeAddress("https://host.example").toString())
        for(url in listOf("http://host.example","https://x:t@host.example","https://host.example/v2",
            "https://host.example/v1/?key=no","https://host.example/#host")){
            assertThrows(IllegalArgumentException::class.java){bridgeAddress(url)}
        }
    }

    @Test fun terminalHandlesSplitUnicodeAndBoundedOutput(){
        val stream=TerminalText()
        val bytes="中文".toByteArray()
        assertEquals("",stream.append(bytes.copyOfRange(0,1)))
        assertEquals("中文",stream.append(bytes.copyOfRange(1,bytes.size)))
        assertEquals("中文OK",stream.append("\u001b[32mOK\u001b[0m".toByteArray()))
        assertEquals(16384,stream.append(ByteArray(32768){65}).length)
    }
}
