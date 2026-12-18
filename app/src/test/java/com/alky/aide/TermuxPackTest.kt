package com.alky.aide

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxPackTest {
    @get:Rule val temp=TemporaryFolder()
    private fun spec(name:String,data:ByteArray)=RuntimeFile(name,data.size.toLong(),
        MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){"%02x".format(it)})

    @Test fun pinnedCatalogOnlyOffersSupportedArchitectures(){
        val json=JSONObject(File("src/main/assets/termux-bash.json").readText())
        assertNull(TermuxPack.read(json,"x86"))
        for(abi in listOf("arm64-v8a","x86_64")){
            val pack=requireNotNull(TermuxPack.read(json,abi))
            assertEquals("libaidebash.so",pack.bash.name)
            assertTrue(pack.urls.first().contains("%2B"))
            assertEquals(4,pack.libraries.size)
            assertTrue(pack.libraries.values.all {it.hash.matches(Regex("[0-9a-f]{64}"))})
        }
        val deps=json.getJSONObject("packs").getJSONObject("arm64-v8a").getJSONObject("libraries")
        deps.put("../new",JSONObject())
        assertThrows(IllegalArgumentException::class.java){TermuxPack.read(json,"arm64-v8a")}
    }

    @Test fun unpackChecksHashesRenamesSonameAndIgnoresUnexpectedFiles(){
        val zip=temp.newFile("bootstrap.zip")
        val bytes=byteArrayOf(1,2,3)
        ZipOutputStream(zip.outputStream()).use {out->
            for(name in listOf("lib/libtest.so.4.5","bin/bash","lib/../../unexpected")){
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        val lib=spec("libtest.so.4",bytes)
        val pack=TermuxPack("tag","1",spec(zip.name,zip.readBytes()),spec("bash",bytes),mapOf("libtest.so.4.5" to lib))
        val stage=temp.newFolder("stage")
        pack.extract(zip,stage)
        assertEquals(listOf(lib.name),stage.list()?.toList())
        assertFalse(File(temp.root,"unexpected").exists())
        assertTrue(pack.verified(stage))
        val extracted=File(stage,lib.name)
        assertTrue(extracted.setWritable(true))
        extracted.writeBytes(byteArrayOf(3,2,1))
        assertFalse(pack.verified(stage))
        zip.writeBytes(zip.readBytes().apply {this[0]=0})
        assertThrows(IllegalArgumentException::class.java){pack.extract(zip,stage)}
    }
}
