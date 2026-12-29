package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PreviewPackagingTest {
    @Test fun signedPreviewKeepsAlignedResourcesAndSecondaryClasses(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val root=File(privateProjectDir(context,id),"workspace")
        val storage=WorkspaceStorage.prefs(context)
        check(root.mkdirs())
        check(storage.edit().putString("root.$id",root.path).commit())
        val ws=Workspace(context,id)
        try {
            assertEquals(root.canonicalFile,ws.root.canonicalFile)
            ws.write("Preview.java",nativeStarter)
            ws.write("docs/notes.txt","资料 A")
            ws.write("assets/docs/notes.txt","同名资料")
            val receipt=ws.buildWithReceipt()
            fun assertNoIntermediates(){
                val cache=File(context.cacheDir,"builds/$id")
                for(name in listOf("input.jar","compiled.dex","unsigned.apk"))assertFalse(File(cache,name).exists())
                for(name in listOf("pending.apk","pending-receipt"))assertFalse(File(ws.projectDir,name).exists())
            }
            assertNoIntermediates()
            val apk=ws.artifact
            assertTrue(ws.readyToInstall)
            assertTrue("assets/assets/" in receipt && "1 项与上层同名" in receipt)
            assertFalse("notes.txt" in receipt || "同名资料" in receipt)
            assertTrue("尚未安装" in receipt)
            val first=apkFileSha256(apk)
            assertEquals(receipt,ws.previewReceipt())
            assertEquals(first,previewFileDigest(ws.previewReceipt()))
            assertTrue(first in receipt)
            assertTrue(first in ws.inspectApk(JSONObject().put("path","")))
            assertTrue("classes2.dex · dev.local.preview.Screen" in ApkInspection.inventory(apk))
            // The install check uses the local record, not central directory extras.
            val buffer=ByteBuffer.wrap(apk.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val name="resources.arsc".toByteArray()
            val start=(0..buffer.limit()-30-name.size).firstOrNull {at->
                buffer.getInt(at)==0x04034b50 && buffer.getShort(at+26).toInt()==name.size &&
                    name.indices.all {buffer[at+30+it]==name[it]}
            } ?: error("resources.arsc missing")
            assertEquals(0,buffer.getShort(start+8).toInt())
            val extra=buffer.getShort(start+28).toInt() and 0xffff
            assertEquals(0,(start+30+name.size+extra)%4)
            ws.write("docs/notes.txt","资料 B")
            assertFalse(ws.readyToInstall)
            assertEquals("",ws.previewReceipt())
            assertNotEquals(first,apkFileSha256(ws.build()))
            assertTrue(ws.readyToInstall)
            val lastGood=apkFileSha256(apk)
            ws.file("Preview.java").writeText("broken preview")
            assertTrue(runCatching {ws.build()}.isFailure)
            assertFalse(ws.readyToInstall)
            assertEquals("",ws.previewReceipt())
            assertEquals(lastGood,apkFileSha256(apk))
            assertTrue(ws.chatArtifacts().isEmpty())
            assertNoIntermediates()
        } finally {
            privateProjectDir(context,id).deleteRecursively()
            File(context.filesDir,"releases/$id").deleteRecursively()
            File(context.cacheDir,"builds/$id").deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            storage.edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }
}
