package com.alky.aide

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PreviewIntegrityTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun previewDigestIsNotACertificateFingerprint(){
        val digest="ef".repeat(32)
        assertNull(previewFileDigest(""))
        assertNull(previewFileDigest("签名证书 SHA-256 "+digest))
        assertNull(previewFileDigest("APK 文件 SHA-256 "+digest.dropLast(1)))
        assertEquals(digest,previewFileDigest("APK 构建完成\nAPK 文件 SHA-256 "+digest+"\nV2"))
    }

    @Test fun equalSizeDoesNotImplyIdenticalApk(){
        val file=folder.newFile()
        file.writeText("abc")
        val digest=apkFileSha256(file)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",digest)
        file.writeText("def")
        assertNotEquals(digest,apkFileSha256(file))
    }

    private val payload="asset".toByteArray()
    private val crc=CRC32().apply {update(payload)}.value
    private val assets=mapOf("report.pdf" to PreviewIntegrity.Asset(payload.size.toLong(),crc))

    // 30-byte local header + "resources.arsc" (14 bytes) is aligned at offset 0.
    private fun archive(shift:Boolean=false,compress:Boolean=false):File {
        val apk=folder.newFile()
        ZipOutputStream(apk.outputStream()).use {zip->
            val entry=ZipEntry("resources.arsc")
            if(shift)entry.extra=byteArrayOf(1,2,1,0,0)
            if(!compress){
                entry.method=ZipEntry.STORED
                entry.size=payload.size.toLong()
                entry.crc=crc
            }
            zip.putNextEntry(entry)
            zip.write(payload)
            zip.closeEntry()
            for(name in listOf("AndroidManifest.xml","classes.dex","assets/report.pdf")){
                zip.putNextEntry(ZipEntry(name))
                zip.write(payload)
                zip.closeEntry()
            }
        }
        return apk
    }

    @Test fun rejectsMissingSecondaryDexMissingAssetsAndChangedPayloadMetadata(){
        val apk=archive()
        PreviewIntegrity.checkArchive(apk,assets,false)
        assertThrows(IllegalStateException::class.java){PreviewIntegrity.checkArchive(apk,assets,true)}
        assertThrows(IllegalStateException::class.java){PreviewIntegrity.checkArchive(apk,emptyMap(),false)}
        val asset=assets.getValue("report.pdf")
        for(change in listOf(assets+("other.pdf" to asset),mapOf("report.pdf" to asset.copy(crc=crc+1)),
            mapOf("report.pdf" to asset.copy(size=asset.size+1)))){
            assertThrows(IllegalStateException::class.java){PreviewIntegrity.checkArchive(apk,change,false)}
        }
    }

    @Test fun rejectsCompressedOrUnalignedResourceTable(){
        for(apk in listOf(archive(shift=true),archive(compress=true))){
            val failure=assertThrows(IllegalStateException::class.java){PreviewIntegrity.checkArchive(apk,assets,false)}
            assertTrue(failure.message.orEmpty().contains("对齐"))
        }
    }
}
