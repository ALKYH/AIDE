package com.alky.aide

import android.content.ContentResolver
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Exercise real shared storage only on an opted-in emulator. Never reuse
 * an existing folder, even if two probes start together. */
internal fun withDeviceDownloadsProbe(flag:String,block:(String,File)->Unit) {
    assumeTrue(Build.HARDWARE=="ranchu" && Build.VERSION.SDK_INT>=30 &&
        InstrumentationRegistry.getArguments().getString(flag)=="yes" && Environment.isExternalStorageManager())
    val root=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    val dir=File(root,"AIDE-QA-"+UUID.randomUUID().toString().take(8))
    check(dir.mkdir())
    try {
        block("primary/${Environment.DIRECTORY_DOWNLOADS}/${dir.name}",dir)
    }finally{
        check(dir.deleteRecursively())
    }
}

class DeviceFilesTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun project(base:File=context.cacheDir,run:(DeviceFiles)->Unit){
        val id=UUID.randomUUID().toString()
        val dir=File(base,"device-files-$id")
        check(dir.mkdir())
        val locations=WorkspaceStorage.prefs(context)
        check(locations.edit().putString("root.$id",dir.path).commit())
        try {
            run(DeviceFiles(Workspace(context,id)))
        } finally {
            dir.deleteRecursively()
            privateProjectDir(context,id).deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            locations.edit().remove("opened.$id").remove("mode.$id").remove("root.$id").commit()
        }
    }

    private fun expectRejected(block:()->Unit){
        assertTrue("unsafe operation unexpectedly succeeded",runCatching(block).isFailure)
    }

    @Test fun entriesAreBoundedToOneDirectoryAndNeverFollowLinks()=project {fs->
        for(invalid in listOf("",".","..","file.md","home/","home//x","home/./x","home/../x",
            "home/a\\x","home/.GiT/config","/data/data","primary/Android/data/secret",
            "tree-fake/path","volume-invalid/name","home/control\n.txt")){
            assertFalse(invalid,fs.valid(invalid))
        }
        val roots=fs.list("")
        assertTrue(roots.any {it.path=="primary" && it.directory})
        assertFalse(roots.any {it.path=="home" || it.name=="项目文件夹"})
        fs.mkdir("home/目录")
        fs.replace("home/目录/测试 A.md",null,"一".toByteArray())
        fs.replace("home/a.txt",null,"x".toByteArray())
        assertEquals(listOf("目录","a.txt"),fs.list("home").map {it.name})
        assertEquals(listOf("测试 A.md"),fs.list("home/目录").map {it.name})
        assertNull(fs.read("home/missing/child"))
        expectRejected {fs.rmdir("home/目录")}
        val link=File(fs.ws.root,"link").toPath()
        val hard=File(fs.ws.root,"hard").toPath()
        val outside=File(context.cacheDir,"outside-"+UUID.randomUUID())
        outside.mkdir()
        val sentinel=File(outside,"sentinel").apply {writeText("untouched")}
        try {
            Files.createSymbolicLink(link,outside.toPath())
            try {
                Os.link(sentinel.path,hard.toString())
            }catch(e:ErrnoException){
                if(e.errno !in setOf(OsConstants.EACCES,OsConstants.EPERM,OsConstants.EOPNOTSUPP))throw e
                // AOSP can prohibit untrusted_app hard links even on its
                // private volume. Still exercise the final-component guard.
                assertFalse(Files.exists(hard))
                Files.createSymbolicLink(hard,sentinel.toPath())
            }
            assertTrue(fs.list("home").none {it.name in listOf("link","hard")})
            expectRejected {fs.local("home/link/sentinel")}
            expectRejected {fs.read("home/link/sentinel")}
            expectRejected {fs.replace("home/link/new.txt",null,"x".toByteArray())}
            expectRejected {fs.read("home/hard")}
            expectRejected {fs.local("home/hard")}
            assertEquals(listOf("sentinel"),outside.list()?.toList())
            assertEquals("untouched",sentinel.readText())
        }finally{
            Files.deleteIfExists(link)
            Files.deleteIfExists(hard)
            outside.deleteRecursively()
        }
        fs.replace("home/目录/测试 A.md","一".toByteArray(),null)
        fs.rmdir("home/目录")
        assertEquals(listOf("a.txt"),fs.list("home").map {it.name})
    }

    @Test fun staleWritersLoseAndNeverTruncateTheWinner()=project(checkNotNull(context.getExternalFilesDir(null))){fs->
        val name="home/concurrent.txt"
        fs.replace(name,null,"base".toByteArray())
        val start=CountDownLatch(1)
        val contenders=List(8){DeviceFiles(Workspace(context,fs.ws.projectId))}
        val executor=Executors.newFixedThreadPool(contenders.size)
        try {
            val calls=contenders.mapIndexed {i,other->
                executor.submit<Boolean>{
                    start.await()
                    runCatching {other.replace(name,"base".toByteArray(),"writer-$i".toByteArray())}.isSuccess
                }
            }
            start.countDown()
            val winners=calls.mapIndexedNotNull {i,f->if(f.get(8,TimeUnit.SECONDS))i else null}
            assertEquals(1,winners.size)
            val winner="writer-"+winners.single()
            assertEquals(winner,fs.read(name)?.decodeToString())
            expectRejected {fs.replace(name,"base".toByteArray(),null)}
            expectRejected {fs.replace(name,null,byteArrayOf())}
            expectRejected {fs.replace(name,winner.toByteArray(),ByteArray(deviceFileLimit+1))}
            assertEquals(winner,fs.read(name)?.decodeToString())
            assertEquals(listOf("concurrent.txt"),fs.ws.root.list()?.toList())
        }finally {executor.shutdownNow()}
    }

    @Test fun sharedDocumentsWhenExplicitlyEnabled(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("probeShared")=="yes" &&
            Build.VERSION.SDK_INT>=30 && Environment.isExternalStorageManager())
        project {fs->
            val path="primary/Documents/AIDE-QA-"+UUID.randomUUID()
            fs.mkdir(path)
            try {
                val file="$path/草稿.txt"
                val data="进度".toByteArray()
                fs.replace(file,null,data)
                assertArrayEquals(data,fs.read(file))
                assertEquals("草稿.txt",fs.list(path).single().name)
                fs.replace(file,data,null)
            }finally {checkNotNull(fs.local(path)).deleteRecursively()}
        }
    }

    @Test fun providerUsesOpaqueIdsVerifiesReceiptsAndRejectsAmbiguity()=project {fs->
        val provider=FixtureProvider(fs.ws.root)
        val authority=context.packageName+".fixture."+UUID.randomUUID()
        provider.attachInfo(context,ProviderInfo().apply {
            this.authority=authority
            exported=true
            grantUriPermissions=true
            readPermission=android.Manifest.permission.MANAGE_DOCUMENTS
            writePermission=android.Manifest.permission.MANAGE_DOCUMENTS
        })
        val resolver=ContentResolver.wrap(provider)
        val uri=DocumentsContract.buildTreeDocumentUri(authority,"opaque:root")
        val docs=DeviceFilesTree(resolver,uri,"tree-test",true)
        val ro=DeviceFilesTree(resolver,uri,"tree-test",false)
        assertEquals("fixture",docs.rootEntry().name)
        assertFalse(ro.rootEntry().writable)
        docs.mkdir("tree-test/子目录")
        val name="tree-test/子目录/notes.txt"
        val first="hello".toByteArray()
        val second="next".toByteArray()
        docs.replace(name,null,first)
        assertArrayEquals(first,ro.read(name))
        expectRejected {ro.replace(name,first,second)}
        expectRejected {docs.replace(name,second,null)}
        // Fail publication after backing up the old document. The provider
        // changes IDs on restoration too. Neither staging file may remain.
        provider.rejectNextPublish=true
        expectRejected {docs.replace(name,first,second)}
        assertArrayEquals(first,docs.read(name))
        assertEquals(listOf("notes.txt"),docs.list("tree-test/子目录").map {it.name})
        docs.replace(name,first,second)
        assertArrayEquals(second,docs.read(name))
        assertEquals(listOf("notes.txt"),docs.list("tree-test/子目录").map {it.name})
        docs.replace(name,second,null)
        assertNull(docs.read(name))
        repeat(2){provider.createDocument("opaque:root","text/plain","重复.txt")}
        assertFalse(docs.list("tree-test").single {it.name=="重复.txt"}.available)
        expectRejected {docs.read("tree-test/重复.txt")}
    }

    /** A real DocumentsProvider bound only to this process. IDs are unrelated
     * to display names and change on each rename, including restoration. */
    internal class FixtureProvider(private val dir:File):DocumentsProvider(){
        var rejectNextPublish=false
        private data class Item(val parent:String,val name:String,val mime:String,val file:File?)
        private val items=mutableMapOf("opaque:root" to Item("","fixture",Document.MIME_TYPE_DIR,null))
        override fun onCreate()=true
        override fun queryRoots(projection:Array<out String>?)=MatrixCursor(arrayOf("root_id"))
        override fun isChildDocument(parentDocumentId:String,documentId:String):Boolean{
            var current=items[documentId]
            while(current!=null){
                if(current.parent==parentDocumentId)return true
                current=items[current.parent]
            }
            return false
        }
        private fun rows(projection:Array<out String>?,include:(String,Item)->Boolean):Cursor{
            val columns=checkNotNull(projection)
            val cursor=MatrixCursor(columns)
            for((id,item) in items){
                if(!include(id,item))continue
                val flags=if(item.file==null)Document.FLAG_DIR_SUPPORTS_CREATE else
                    Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_WRITE
                cursor.addRow(columns.map {column->when(column){
                    Document.COLUMN_DOCUMENT_ID->id
                    Document.COLUMN_DISPLAY_NAME->item.name
                    Document.COLUMN_MIME_TYPE->item.mime
                    Document.COLUMN_FLAGS->flags
                    Document.COLUMN_SIZE->item.file?.length() ?: 0L
                    else->0L
                }})
            }
            return cursor
        }
        override fun queryDocument(documentId:String,projection:Array<out String>?)=
            rows(projection){id,_->id==documentId}
        override fun queryChildDocuments(parentDocumentId:String,projection:Array<out String>?,sortOrder:String?)=
            rows(projection){_,doc->doc.parent==parentDocumentId}
        override fun createDocument(parentDocumentId:String,mimeType:String,displayName:String):String{
            val id=UUID.randomUUID().toString()
            items[id]=Item(parentDocumentId,displayName,mimeType,if(mimeType==Document.MIME_TYPE_DIR)null
                else File(dir,id).apply {createNewFile()})
            return id
        }
        override fun openDocument(documentId:String,mode:String,signal:CancellationSignal?)=
            ParcelFileDescriptor.open(checkNotNull(items[documentId]?.file),ParcelFileDescriptor.parseMode(mode))
        override fun renameDocument(documentId:String,displayName:String):String{
            if(rejectNextPublish && items[documentId]?.name?.startsWith("AIDE-pending-")==true){
                rejectNextPublish=false
                throw java.io.FileNotFoundException("fixture rejected publish")
            }
            val newId=UUID.randomUUID().toString()
            items[newId]=checkNotNull(items.remove(documentId)).copy(name=displayName)
            return newId
        }
        override fun deleteDocument(documentId:String){items.remove(documentId)?.file?.delete()}
    }
}
