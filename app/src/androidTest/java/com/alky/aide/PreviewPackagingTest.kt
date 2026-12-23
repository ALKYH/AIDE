package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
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
            val apk=ws.build()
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
        } finally {
            privateProjectDir(context,id).deleteRecursively()
            File(context.filesDir,"releases/$id").deleteRecursively()
            File(context.cacheDir,"builds/$id").deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            storage.edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }
}
