package com.alky.aide

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CodexRuntimeTest {
    @get:Rule val temp = TemporaryFolder()
    private val sources = listOf("https://github.com/test", "https://gh-proxy.com/test")

    @Test fun originSuccessSkipsMirror() {
        val requested = mutableListOf<String>()
        fetchCodexArchive(sources) { requested += it }
        assertEquals(sources.take(1), requested)
    }

    @Test fun rejectedOriginFallsBackAndBothFailuresIdentifySources() {
        for (failure in listOf(IOException("timeout"), IllegalArgumentException("digest"))) {
            val requested = mutableListOf<String>()
            fetchCodexArchive(sources) {
                requested += it
                if (it == sources.first()) throw failure
            }
            assertEquals(sources, requested)
        }
        val error = assertThrows(IOException::class.java) { fetchCodexArchive(sources) { throw IOException("HTTP 503") } }
        assertTrue(error.message.orEmpty().contains("github.com"))
        assertTrue(error.message.orEmpty().contains("gh-proxy.com"))
    }

    @Test fun extractsOnlyPinnedLibrariesAndRejectsSameSizeCorruption() {
        val bytes = byteArrayOf(1, 2, 3)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val lib = RuntimeFile("libaide_codex.so", bytes.size.toLong(), hash)
        val pack = CodexPack("v1", RuntimeFile("asset.zip", 0L, ""), listOf(lib))
        val zip = temp.newFile()
        val dest = temp.newFolder()
        ZipOutputStream(zip.outputStream()).use {
            for (name in listOf(lib.name, "../ignored")) {
                it.putNextEntry(ZipEntry(name))
                it.write(bytes)
                it.closeEntry()
            }
        }
        pack.unpack(zip, dest)
        assertTrue(pack.installed(dest))
        assertTrue(lib.matches(File(dest, lib.name)))
        assertFalse(File(dest.parentFile, "ignored").exists())
        val wrong = pack.copy(libraries = listOf(lib.copy(hash = "0".repeat(64))))
        assertThrows(IllegalArgumentException::class.java) { wrong.unpack(zip, temp.newFolder()) }
    }
}
