package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run with a disposable emulator and the v3 component (-e livePython yes). */
class PythonLiveFilesTest {
    private fun project(block: suspend (Workspace, AgentPython) -> Unit) = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("livePython") == "yes" && disposableAgentDevice())
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(CPython.version, CPython.installedVersion(app))
        val id = UUID.randomUUID().toString()
        val store = WorkspaceStorage.prefs(app)
        val prefs = app.getSharedPreferences("studio",0)
        val old = prefs.getString("pythonEngine",null)
        val timeout = prefs.getString("pythonTimeout",null)
        val dir = privateProjectDir(app,id)
        val root = File(dir,"workspace")
        check(root.mkdirs())
        try {
            store.edit().putString("root.$id",root.path).commit()
            prefs.edit().putString("pythonEngine","CPython").putString("pythonTimeout","30").commit()
            app.getSharedPreferences(projectPrefs(id),0).edit().putString("projectType","general").commit()
            block(Workspace(app,id), AgentPython(app,id))
        } finally {
            prefs.edit().putString("pythonEngine",old).putString("pythonTimeout",timeout).commit()
            dir.deleteRecursively()
            app.deleteSharedPreferences(projectPrefs(id))
            store.edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    @Test fun onlySuccessfulAuthorizedReadsProveEarlierOutputs()=project {ws,engine->
        ws.write("step.txt","17")
        val progress=TurnProgress("另存为 step.txt",setOf(pythonTool),priorFacts=setOf("step.txt"))
        val read="from pathlib import Path\nx=Path('step.txt').read_text()"
        val files=PythonWorkspace(ws,verifiedRead=progress::verifiedRead){_,_,_->true}
        files.run(engine,"print('step.txt')")
        assertNotNull(progress.missing())
        val denied=PythonWorkspace(ws,verifiedRead=progress::verifiedRead){op,_,_->op!="read_file"}
        assertTrue(runCatching {denied.run(engine,read)}.isFailure)
        assertNotNull(progress.missing())
        assertTrue(runCatching {files.run(engine,read+"\nraise ValueError()")}.isFailure)
        assertNotNull(progress.missing())
        files.run(engine,read+"\nPath('final.txt').write_text(str(int(x)+1))")
        assertEquals("18",ws.readSource("final.txt"))
        assertNull(progress.missing())
    }

    @Test fun dynamicFilesStreamOverTheIsolatedSocket()=project {ws,engine->
        val data=ByteArray(3*1024*1024) { (it%251).toByte() }
        ws.write("data/a/never.txt","do not read")
        ws.file("data/a/样本.bin").writeBytes(data)
        val reads=mutableListOf<String>()
        val inputs=mapOf("path.txt" to "data/a/样本.bin".toByteArray(),"extra.bin" to data)
        val files=PythonWorkspace(ws,inputs){op,args,_->
            if(op=="read_file")reads+=args.getString("path")
            true
        }
        val result=files.run(engine,"""
            import os, pathlib, shutil
            Path = pathlib.Path
            p = Path(Path('/input/path.txt').read_text())
            assert p.is_file() and p.stat().st_size == 3145728
            assert p.name in os.listdir(p.parent)
            assert 'never.txt' in [e.name for e in os.scandir(p.parent)]
            assert any('never.txt' in files for _,_,files in os.walk('data'))
            assert (Path('/projects/current') / p).read_bytes() == Path('/input/extra.bin').read_bytes()
            shutil.copyfile(p,'/output/result.bin')
            with open(str(p), 'r+b') as out:
                out.seek(2100000)
                out.write(b'new')
            Path('/home/note.txt').write_text('saved')
            print('remote-ok')
        """.trimIndent())
        assertTrue(result,result.startsWith("remote-ok"))
        assertEquals(listOf("data/a/样本.bin"),reads)
        assertEquals("saved",ws.readSource(".aide/home/note.txt"))
        assertArrayEquals(data,ws.file("output/result.bin").readBytes())
        "new".toByteArray().copyInto(data,2100000)
        assertArrayEquals(data,ws.file("data/a/样本.bin").readBytes())
    }

    @Test fun missingDeviceAliasIsCreatedOnlyForApprovedWrites()=project {ws,engine->
        check(ws.preferences.edit().putString("projectType",deviceType).commit())
        val journal=DeviceJournal(DeviceFiles(ws))
        try {
            val author=DeviceAuthor("first",UUID.randomUUID().toString(),"py-1",pythonTool)
            val root=DeviceTurn(journal,"home",emptyList())
            val files=PythonWorkspace(ws,device=root,author=author){_,_,_->true}
            val path="home/output/nested/global.txt"
            files.run(engine,"import os; assert os.path.isdir('/output')")
            assertNull(journal.files.stat("home/output"))
            val script="""
                from pathlib import Path
                Path('/output/nested').mkdir()
                Path('/storage/output/nested/global.txt').write_text('saved')
            """.trimIndent()
            val deny=PythonWorkspace(ws,device=root,author=author){op,args,_->
                op!="write_file" || args.optString("path")!="home/output"
            }
            assertTrue(runCatching {deny.run(engine,script)}.isFailure)
            assertNull(journal.files.stat("home/output"))
            files.run(engine,script)
            assertEquals("saved",journal.text(path))
            assertEquals(setOf("home/output","home/output/nested",path),
                journal.turn(author.thread,author.turn).map {it.path}.toSet())
            assertEquals(3,journal.undoTurn(author.thread,author.turn))
            assertNull(journal.files.stat("home/output"))
        } finally {
            journal.clearHistory()
        }
    }

    @Test fun renamesDeletesAndSnapshotsShareOneTurn()=project {ws,engine->
        ws.write("original","before")
        ws.write("obsolete","old")
        val snapshots=TurnSnapshots(File(privateProjectDir(ws.context,ws.projectId),"chat-snapshots.git"),ws::file)
        val who=DeviceAuthor("first",UUID.randomUUID().toString(),"py-1",pythonTool)
        val files=PythonWorkspace(ws,author=who,snapshots=snapshots){_,_,_->true}
        files.run(engine,"""
            import os
            os.mkdir('new')
            os.rename('original','new/copied')
            os.unlink('obsolete')
        """.trimIndent())
        assertEquals("before",ws.readSource("new/copied"))
        assertFalse(ws.file("original").exists())
        assertFalse(ws.file("obsolete").exists())
        // The new folder and all three file paths must be restored together.
        assertEquals(4,snapshots.undo(who.thread,who.turn))
        assertFalse(ws.file("new").exists())
        assertEquals("before",ws.readSource("original"))
        assertEquals("old",ws.readSource("obsolete"))
        assertFalse(ws.file("new/copied").exists())
    }

    @Test fun deniedOrFailedScriptsNeverPublishPartialChanges()=project {ws,engine->
        ws.write("data.txt","before")
        val denied=PythonWorkspace(ws){op,args,_->op!="write_file" || args.optString("path")!="data.txt"}
        val script="""from pathlib import Path
Path("new.txt").write_text("new")
Path("data.txt").write_text("late")"""
        assertTrue(runCatching {denied.run(engine,script)}.isFailure)
        assertFalse(ws.file("new.txt").exists())
        assertEquals("before",ws.readSource("data.txt"))
        val allow=PythonWorkspace(ws){_,_,_->true}
        assertTrue(runCatching {allow.run(engine,script+"\nraise ValueError('oops')")}.isFailure)
        assertFalse(ws.file("new.txt").exists())
        val conflict=PythonWorkspace(ws){op,_,_->if(op=="write_file")ws.write("data.txt","other");true}
        assertTrue(runCatching {conflict.run(engine,script)}.isFailure)
        assertFalse(ws.file("new.txt").exists())
        assertEquals("other",ws.readSource("data.txt"))
    }
}
