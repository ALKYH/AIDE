package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GradleDiscoveryTest {
    private fun checkout(run:(Workspace)->Unit){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val dir=privateProjectDir(ctx,id)
        val root=File(dir,"workspace")
        check(File(root,".git").mkdirs())
        val storage=WorkspaceStorage.prefs(ctx)
        check(storage.edit().putString("root.$id",root.path).commit())
        try {run(Workspace(ctx,id))}
        finally {
            dir.deleteRecursively()
            ctx.deleteSharedPreferences(projectPrefs(id))
            storage.edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    @Test fun selectionAndLastFileTakePrecedenceOverHints()=checkout {ws->
        val script="app/nested/settings.gradle.kts"
        ws.write(script,"// nested")
        ws.preferences.edit().putString("gradleRoot","moved").apply()
        assertEquals(script,openProject(ws.context,ws.projectId).path)
        assertEquals("moved",ws.preferences.getString("gradleRoot",null))
        assertFalse(ws.preferences.contains("lastFile"))
        assertEquals(script,Workspace(ws.context,ws.projectId).gradleEntryFile(search=false))
        ws.write("settings.gradle","// root")
        ws.write("other/settings.gradle","// selected")
        ws.preferences.edit().putString("gradleRoot","other").apply()
        assertEquals("other/settings.gradle",openProject(ws.context,ws.projectId).path)
        ws.preferences.edit().putString("lastFile",script).apply()
        assertEquals(script,openProject(ws.context,ws.projectId).path)
        assertEquals(listOf("","other","app/nested"),ws.gradleRoots())
    }

    @Test fun deletedAndLinkedRootsAreRecheckedAndMissesDoNotStick()=checkout {ws->
        val script="old/settings.gradle"
        ws.write(script,"// old")
        assertTrue(runBlocking {ws.hasAnyGradleRoot()})
        val path=ws.file(script).toPath()
        Files.delete(path)
        ws.write("notes.txt","// not a settings file")
        Files.createSymbolicLink(path,ws.file("notes.txt").toPath())
        assertFalse(runBlocking {ws.hasAnyGradleRoot()})
        assertTrue(ws.gradleRoots().isEmpty())
        ws.write("new/settings.gradle.kts","// added")
        assertTrue(runBlocking {ws.hasAnyGradleRoot()})
        assertEquals("new/settings.gradle.kts",ws.gradleEntryFile(search=false))
    }

    @Test fun cancelledWalkNeverBecomesAHint()=checkout {ws->
        ws.write("nested/settings.gradle","// nested")
        var checks=0
        val failure=runCatching {
            ws.gradleEntryFile {if(++checks==2)throw CancellationException("superseded")}
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertNull(ws.gradleEntryFile(search=false))
    }
}
