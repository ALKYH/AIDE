package com.alky.aide

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CodexRuntimeTest {
    @get:Rule val temp = TemporaryFolder()
    private val sources = listOf("https://github.com/test", "https://gh-proxy.com/test")

    @Test fun mobileCatalogIsDirectAndLeavesOtherSettingsIntact() {
        val home = temp.newFolder()
        val config = File(home, "config.toml")
        val other = "[history]\npersistence = \"none\"\n"
        config.writeText(other)
        val name = "codex-direct-models.json"
        val catalog = File("src/main/assets", name).readBytes()
        val models = org.json.JSONObject(String(catalog)).getJSONArray("models")
        assertTrue(models.length() > 0)
        for (i in 0 until models.length()) {
            val model = models.getJSONObject(i)
            assertEquals("direct", model.getString("tool_mode"))
            assertTrue(model.getString("base_instructions").isNotBlank())
        }
        installDirectCatalog(home, catalog)
        File(home, name).writeText("stale")
        installDirectCatalog(home, catalog)
        assertArrayEquals(catalog, File(home, name).readBytes())
        val provider = "model_providers.aide.name = \"AIDE\"\n"
        val retryOnly = "model_providers.aide.request_max_retries = 0\nmodel_providers.aide.stream_max_retries = 0\nskills.bundled.enabled = false\n" + other
        val setting = "model_catalog_json = \"$name\"\n"
        assertEquals(setting + provider + retryOnly, config.readText())
        config.writeText(setting + retryOnly)
        installDirectCatalog(home, catalog)
        installDirectCatalog(home, catalog)
        assertEquals(provider + setting + retryOnly, config.readText())
        val custom = "model_catalog_json = \"custom.json\"\n" + other
        config.writeText(custom)
        installDirectCatalog(home, catalog)
        assertEquals(custom, config.readText())
    }

    @Test fun newDownloadsResolveToTheSameGoalEngineAsFullAndPreserveLegacyPins() {
        fun catalog(file:String)=JSONObject(File("src/main/assets",file).readText())
        val r1=checkNotNull(CodexPack.read(catalog("codex-engines.json"),"arm64-v8a"))
        val json=catalog("codex-goals.json")
        val latest=checkNotNull(CodexPack.read(json,"arm64-v8a"))
        assertTrue(r1.tag.endsWith("-r1") && latest.tag.endsWith("-r2"))
        assertNotEquals(r1.archive.hash,latest.archive.hash)
        assertEquals("https://github.com/ALKYH/AIDE/releases/download/v3.5.2/"+latest.archive.name,latest.urls.first())
        assertEquals("https://gh-proxy.com/"+latest.urls.first(),latest.urls.last())
        assertTrue(r1.urls.first().contains("/"+r1.tag+"/"))
        json.put("release","../other")
        assertThrows(IllegalArgumentException::class.java){CodexPack.read(json,"arm64-v8a")}
    }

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

    private fun fileInfo(bytes: ByteArray) = JSONObject().put("size", bytes.size).put("sha256",
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })

    @Test fun offlinePackRejectsUnknownAbiLibraryAndInvalidArchiveHash() {
        val info = fileInfo(byteArrayOf(1))
        val libs = JSONObject().put("libaide_codex_android.so", info).put("libaide_codex.so", info)
        val spec = fileInfo(byteArrayOf(2)).put("asset","offline.zip").put("libraries", libs)
        val catalog = JSONObject().put("tag","offline").put("packs",JSONObject().put("arm64-v8a", spec))
        assertNull(CodexPack.read(catalog,"x86_64"))
        assertNotNull(CodexPack.read(catalog,"arm64-v8a"))
        libs.put("extra.so", info)
        assertThrows(IllegalArgumentException::class.java) { CodexPack.read(catalog,"arm64-v8a") }
        libs.remove("extra.so")
        spec.put("sha256","../untrusted")
        assertThrows(IllegalArgumentException::class.java) { CodexPack.read(catalog,"arm64-v8a") }
    }

    @Test fun offlineTransferVerifiesBothLayersAndPreservesPreviousPackOnFailureOrCancel() {
        val libs = JSONObject()
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use { out ->
            listOf("libaide_codex_android.so","libaide_codex.so").forEach { name ->
                val content = name.toByteArray()
                out.putNextEntry(ZipEntry(name))
                out.write(content)
                out.closeEntry()
                libs.put(name, fileInfo(content))
            }
        }
        val bytes = zip.readBytes()
        val spec = fileInfo(bytes).put("asset","offline.zip").put("libraries",libs)
        val catalog = JSONObject().put("tag","offline").put("packs",JSONObject().put("arm64-v8a",spec))
        val pack = checkNotNull(CodexPack.read(catalog,"arm64-v8a"))
        val folder = temp.newFolder()
        val fallback = File(folder,"f".repeat(64)).also { it.mkdir() }
        val old = File(fallback,"libaide_codex.so").apply { writeText("original") }
        val target = File(folder,pack.archive.hash)
        fun transfer(input: ByteArray, selected: CodexPack = pack, commit: () -> Unit = {}) {
            selected.installIn(folder,commit) { file ->
                input.inputStream().use { selected.archive.receive(it,file) {} }
            }
        }
        val corrupt = bytes.clone().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        for (bad in listOf(corrupt,bytes.copyOf(bytes.size-1),bytes+byteArrayOf(1))) {
            assertThrows(IllegalArgumentException::class.java) { transfer(bad) }
        }
        val wrong = pack.copy(libraries=pack.libraries.map {it.copy(hash="0".repeat(64))})
        assertThrows(IllegalArgumentException::class.java) { transfer(bytes,wrong) }
        assertThrows(CancellationException::class.java) { transfer(bytes) { throw CancellationException() } }
        assertEquals(listOf(fallback),folder.listFiles()!!.toList())
        transfer(bytes)
        assertTrue(pack.verified(target))
        assertEquals("original",old.readText())
        assertThrows(IllegalArgumentException::class.java) { transfer(corrupt) }
        assertTrue(pack.verified(target))
        assertEquals(setOf(fallback,target),folder.listFiles()!!.toSet())
    }
}
