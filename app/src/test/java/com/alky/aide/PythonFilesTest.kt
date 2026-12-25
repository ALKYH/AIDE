package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class PythonFilesTest {
    @get:Rule val tmp=TemporaryFolder()
    private fun path(p:String,hex:String?=null)=JSONObject().put("p",p).apply { if(hex!=null)put("b",hex) }

    @Test fun binaryAndEmptyDirectoriesSurviveProjectScopedRoundTrip(){
        val a=PythonFiles(tmp.root,"default")
        val b=PythonFiles(tmp.root,UUID.randomUUID().toString())
        a.write(JSONArray().put(path("lib")).put(path("lib/data.bin","00ff")).put(path("empty")),64)
        b.write(JSONArray().put(path("data","aa")),64)
        assertEquals("00ff",a.read().getJSONObject(1).getString("b"))
        a.clear(false)
        assertEquals(0,a.read().length())
        assertEquals("aa",b.read().getJSONObject(0).getString("b"))
        b.clear(true)
        assertEquals(0L,b.usedBytes())
    }

    @Test fun invalidGuestSnapshotCannotReplacePreviousFiles(){
        val store=PythonFiles(tmp.root,"default")
        store.write(JSONArray().put(path("ok","ff")),8)
        for(bad in listOf(JSONArray().put(path("../outside","00")),JSONArray().put(path("/absolute","00")),
            JSONArray().put(path("missing/child")),JSONArray().put(path("a")).put(path("a")),
            JSONArray().put(path("a","abc")),JSONArray().put(path("a","zz")),JSONArray().put(path("a","ab".repeat(9))))){
            assertThrows(IllegalArgumentException::class.java){store.write(bad,8)}
            assertEquals("ok",store.read().getJSONObject(0).getString("p"))
        }
    }

    @Test fun projectVariablesStayLocalAndAreClearedWithTheEnvironment(){
        val a=PythonFiles(tmp.root,"default")
        val b=PythonFiles(tmp.root,UUID.randomUUID().toString())
        a.setEnvironment("MODE=测试\nFLAGS=a=b")
        a.write(JSONArray(),64)
        assertEquals("a=b",PythonFiles.parseEnvironment(a.environmentText()).getString("FLAGS"))
        assertEquals("",b.environmentText())
        for(text in listOf("MODE", "MODE=x\nMODE=y", "HOME=/", "A="+"x".repeat(4096)))
            assertThrows(IllegalArgumentException::class.java){a.setEnvironment(text)}
        a.clear(false)
        assertEquals(0L,a.projectBytes())
    }

    @Test fun offlineCommandAndPlanModeRespectToolSelection(){
        val history=JSONArray().put(msg("user","/python print(42)"))
        val call=localStep(history,null){""}.getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function")
        assertEquals(pythonTool,call.getString("name"))
        assertEquals("print(42)",JSONObject(call.getString("arguments")).getString("code"))
        assertFalse(pythonTool in permittedTools(setOf(pythonTool),AgentMode.PLAN,null))
    }

    private fun archive(vararg pairs:Pair<String,String>):ByteArray{
        val data=java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(data).use {zip->
            pairs.forEach {(name,body)->
                zip.putNextEntry(java.util.zip.ZipEntry(name))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }
        }
        return data.toByteArray()
    }
    @Test fun purePackagesAreProjectLocalAndUpdatesAreAtomic(){
        val store=PythonFiles(tmp.root,"default")
        val module=archive("demo/__init__.py" to "x=1","demo/core.py" to "x=2","demo.dist-info/METADATA" to "demo")
        store.install(PythonModules.parse("test.whl",module.inputStream()))
        assertEquals(listOf("demo"),PythonModules.names(store.libraries()))
        assertEquals("x=2",store.libraries()["demo/core.py"])
        assertTrue(PythonFiles(tmp.root,UUID.randomUUID().toString()).libraries().isEmpty())
        assertThrows(IllegalArgumentException::class.java){store.install(mapOf("demo.py" to "x=0"))}
        assertEquals("x=1",store.libraries()["demo/__init__.py"])
        assertEquals(0,store.read().length())
        store.remove("demo")
        assertEquals(0L,store.usedBytes())
        store.install(mapOf("main.py" to "x=2"))
        store.clear(false)
        assertEquals(0L,store.usedBytes())
    }

    @Test fun invalidOrOversizedModuleArchivesAreRejected(){
        for((path,body) in listOf("../evil.py" to "", "/abs.py" to "", "foo/bar.py" to "",
            "foo.so" to "not a source","a.dist-info/RECORD" to "0".repeat(PythonModules.LIMIT+1))){
            val blob=archive("good.py" to "x=1",path to body)
            assertThrows(IllegalArgumentException::class.java){
                PythonModules.parse("test.zip",blob.inputStream())
            }
        }
    }
}
