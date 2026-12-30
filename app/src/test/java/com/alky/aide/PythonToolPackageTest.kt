package com.alky.aide

import java.io.*
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PythonToolPackageTest {
    @get:Rule val tmp=TemporaryFolder()
    private val action=PythonAction("mul","翻倍","def run(args): return args['n'] * 2","""{"n":5}""")
    private val example=PythonToolPackage(action,"1.2.3",setOf("file.read"),"numpy==2.0.1\nclick\n",
        "# 试用\n",mapOf("zero" to """{"n":0}"""))
    private fun archiveWith(change:(MutableMap<String,ByteArray>)->Unit):InputStream {
        val files=linkedMapOf<String,ByteArray>()
        ZipInputStream(ToolArchive.export(example).inputStream()).use {zip->
            while(true){
                val entry=zip.nextEntry ?: break
                files[entry.name]=zip.readBytes()
            }
        }
        change(files)
        val data=ByteArrayOutputStream()
        ZipOutputStream(data).use {out->
            files.forEach {(name,bytes)->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return data.toByteArray().inputStream()
    }

    @Test fun archiveRoundtripSeparatesLocalStateFromPortableCode(){
        val disabled=example.copy(action=action.copy(enabled=false))
        val parsed=ToolArchive.parse(ToolArchive.export(disabled).inputStream())
        assertEquals(example,parsed)
        assertEquals(example,PythonToolPackage.decode(example.encode()))
        assertEquals("1.2.4",example.nextVersion())
        assertEquals("1.3.0",example.copy(version="1.2.9999999").nextVersion())
        assertEquals("2.0.0",example.copy(version="1.9999999.9999999").nextVersion())
        assertTrue(example.copy(version="1.10.0").newerThan(example))
        assertFalse(example.copy(version="1.2.2").newerThan(example))
        assertFalse(example.newerThan(example))
    }

    @Test fun rejectsUnknownExecutableOrOversizeAndMalformedEntries(){
        fun bad(change:(MutableMap<String,ByteArray>)->Unit){
            val input=archiveWith(change)
            assertThrows(Exception::class.java){ToolArchive.parse(input)}
        }
        bad{it["../main.py"]=byteArrayOf(1)}
        bad{it["tests/check.py"]=byteArrayOf(1)}
        bad{it["tests/other.json"]="[]".toByteArray()}
        bad{it["tests/other.json"]=("{\"n\":"+"[".repeat(256)+"0"+"]".repeat(256)+"}").toByteArray()}
        bad{it["tests/sample.json"]="{}".repeat(2).toByteArray()}
        bad{it["main.py"]=ByteArray(24577){65}}
        bad{it["main.py"]=byteArrayOf(0x80.toByte())}
        bad{it["requirements.txt"]="--extra-index-url example".toByteArray()}
        bad{it.remove("tests/sample.json")}
        bad{it.remove("README.md")}
        assertThrows(Exception::class.java){ToolArchive.parse(ByteArray(96*1024+1).inputStream())}
    }

    @Test fun rejectsUnknownScopesOrVersionAndArbitraryManifestDirectives(){
        fun bad(key:String,value:Any){
            val input=archiveWith {files->
                files["tool.json"]=JSONObject(files.getValue("tool.json").decodeToString())
                    .put(key,value).toString().toByteArray()
            }
            assertThrows(Exception::class.java){ToolArchive.parse(input)}
        }
        bad("permissions",JSONArray(listOf("root")))
        bad("permissions",JSONArray(listOf("file.read","file.read")))
        bad("version","-1.2.3")
        bad("version","1.0.00")
        bad("entry","other.py")
        bad("postinstall","hook()")
        bad("runtime","shell")
        bad("id","../bin")
        bad("schema","1")
    }

    @Test fun legacyProjectUpgradesOnlyOnWriteAndKeepsItsToolApi(){
        val original=File(tmp.root,"default.tools")
        GZIPOutputStream(original.outputStream()).use {
            it.write(JSONArray(listOf(action.json())).toString().toByteArray())
        }
        val before=original.readBytes()
        val store=PythonFiles(tmp.root,"default")
        val old=store.versions().single()
        assertEquals(PythonToolPackage(action),old.current)
        assertArrayEquals(before,original.readBytes())
        store.installPackage(old,example)
        assertEquals(example,store.packageFor(action))
        assertEquals(listOf(action),store.tools())
        val other=action.copy(name="other")
        store.replace(null,other)
        store.replace(other,null)
        assertEquals(example,store.packageFor(action))
        val updated=action.copy(source="def run(a): return 9")
        store.replace(action,updated)
        assertEquals(example.copy(action=updated,version="1.2.4"),store.packageFor(updated))
        assertThrows(IllegalStateException::class.java){store.packageFor(action)}
        assertThrows(IllegalStateException::class.java){store.installPackage(old,example)}
        store.replace(updated,null)
        assertTrue(store.versions().isEmpty())
        assertEquals(0L,store.projectBytes())
    }

    @Test fun staleUpdatesFailAndRestoreKeepsDisabledAndVersionOrder(){
        val store=PythonFiles(tmp.root,"default")
        store.installPackage(null,example)
        val one=store.versions().single()
        assertThrows(IllegalStateException::class.java){store.installPackage(one,example)}
        store.replace(action,action.copy(enabled=false))
        assertThrows(IllegalStateException::class.java){store.installPackage(one,example.copy(version="2.0.0"))}
        assertTrue(store.versions().single().history.isEmpty())
        for(i in 4..9){
            val old=store.versions().single()
            store.installPackage(old,example.copy(version="1.2.$i",readme="$i"))
        }
        val rollback=store.versions().single()
        assertEquals(listOf("1.2.8","1.2.7","1.2.6"),rollback.history.map {it.version})
        store.installPackage(rollback,rollback.restore(rollback.history.last()))
        val latest=store.versions().single()
        assertFalse(latest.current.action.enabled)
        assertEquals("6",latest.current.readme)
        assertEquals("1.2.10",latest.current.version)
        assertThrows(IllegalStateException::class.java){store.clearVersions(rollback)}
        store.clearVersions(latest)
        assertEquals(ToolVersions(latest.current),store.versions().single())
    }
}
