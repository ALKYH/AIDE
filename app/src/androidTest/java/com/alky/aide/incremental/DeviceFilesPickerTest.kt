package com.alky.aide

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Opt in only on a disposable emulator. Exercise the actual system picker
 * and ExternalStorageProvider. Neither the selected directory nor the
 * persisted grant is reused in subsequent tests. */
class DeviceFilesPickerTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext

    private fun confirm(marker:String,vararg actions:String){
        val until=SystemClock.elapsedRealtime()+12000
        var labels=listOf<String>()
        while(SystemClock.elapsedRealtime()<until){
            SystemClock.sleep(200)
            val root=instrumentation.uiAutomation.rootInActiveWindow ?: continue
            if(root.packageName?.toString() !in setOf("com.android.documentsui","com.google.android.documentsui"))continue
            val nodes=mutableListOf<AccessibilityNodeInfo>()
            fun collect(n:AccessibilityNodeInfo){
                if(n.isVisibleToUser)nodes+=n
                for(i in 0 until n.childCount)n.getChild(i)?.let(::collect)
            }
            collect(root)
            labels=nodes.mapNotNull {it.text?.toString() ?: it.contentDescription?.toString()}
            // The marker is either a unique child in this test's directory
            // or that exact directory's name in the system confirmation.
            if(labels.none {marker in it})continue
            val button=nodes.firstOrNull {node->node.isEnabled && node.isClickable &&
                actions.any {it.equals(node.text?.toString()?.trim(),true)}}
            if(button?.performAction(AccessibilityNodeInfo.ACTION_CLICK)==true)return
        }
        error("未找到测试目录内的授权操作 "+actions.first()+" · "+labels.takeLast(4))
    }

    @Test fun grantScopeSurvivesReopenAndIsRevokedOnlyAfterLastProject(){
        assumeTrue(Build.HARDWARE=="ranchu" && Build.VERSION.SDK_INT>=30 &&
            InstrumentationRegistry.getArguments().getString("probeDocumentsUi")=="yes" &&
            Environment.isExternalStorageManager())
        val token=UUID.randomUUID().toString().take(8)
        val name="QA-$token"
        val marker="Target-$token"
        val directory=File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),name)
        check(directory.mkdir())
        val ids=List(2){UUID.randomUUID().toString()}
        val projects=mutableListOf<DeviceFiles>()
        try {
            check(File(directory,marker).mkdir())
            val locations=WorkspaceStorage.prefs(context)
            for(id in ids){
                val home=File(context.cacheDir,"picker-$id")
                check(locations.edit().putString("root.$id",home.path).commit())
                projects+=DeviceFiles(Workspace(context,id))
            }
            val authority="com.android.externalstorage.documents"
            val id="primary:Documents/$name"
            val request=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri(authority,id)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            val result=ArrayBlockingQueue<Intent>(1)
            ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
                .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {activity->
                activity.onActivity {host->
                    host.activityResultRegistry.register("picker-$token",ActivityResultContracts.StartActivityForResult()){
                        if(it.resultCode==Activity.RESULT_OK)it.data?.let(result::offer)
                    }.launch(request)
                }
                confirm(marker,"Use this folder","使用此文件夹","使用这个文件夹")
                confirm(name,"Allow","允许")
                val intent=checkNotNull(result.poll(8,TimeUnit.SECONDS))
                val uri=checkNotNull(intent.data)
                assertEquals(authority,uri.authority)
                assertEquals(id,DocumentsContract.getTreeDocumentId(uri))
                val (first,other)=projects
                val root=first.grant(uri,intent.flags)
                val path="$root/$marker/file.txt"
                assertNull(first.local(path))
                assertFalse(other.valid(path))
                val saved="original".toByteArray()
                first.replace(path,null,saved)
                val reopened=DeviceFiles(Workspace(context,ids.first()))
                assertArrayEquals(saved,reopened.read(path))
                assertEquals(root,other.grant(uri,intent.flags))
                // One real assistant turn touches an existing SAF document and a
                // separate, explicitly referenced project file. Re-open before undo.
                val projectLog=DeviceJournal(reopened)
                val local="home/引用.txt"
                val task=DeviceTurn(projectLog,"$root/$marker",listOf(local))
                val author=DeviceAuthor("files","shared","first","write_file")
                task.write(path,task.before(path),"授权目录",author)
                task.write(local,task.before(local),"本地资料",author.copy(call="second"))
                assertEquals("授权目录",File(directory,"$marker/file.txt").readText())
                val restored=DeviceJournal(first)
                assertEquals(setOf(path,local),restored.summary("files","shared").map {it.path}.toSet())
                assertEquals(2,restored.undoTurn("files","shared"))
                assertArrayEquals(saved,reopened.read(path))
                assertNull(first.read(local))
                assertTrue(restored.net().isEmpty())
                first.forget(root)
                assertFalse(reopened.valid(path))
                assertArrayEquals(saved,other.read(path))
                val after="updated".toByteArray()
                other.replace(path,saved,after)
                assertArrayEquals(after,File(directory,"$marker/file.txt").readBytes())
                assertTrue(runCatching {other.replace(path,saved,null)}.isFailure)
                other.replace(path,after,null)
                other.forget(root)
                assertFalse(context.contentResolver.persistedUriPermissions.any {it.uri==uri})
            }
        }finally{
            for(fs in projects){
                DeviceJournal(fs).clearHistory()
                fs.list("").filter {it.path.startsWith("tree-")}.forEach {fs.forget(it.path)}
                fs.ws.root.deleteRecursively()
                privateProjectDir(context,fs.ws.projectId).deleteRecursively()
                context.deleteSharedPreferences(projectPrefs(fs.ws.projectId))
                WorkspaceStorage.prefs(context).edit().remove("root."+fs.ws.projectId).remove("opened."+fs.ws.projectId).commit()
            }
            directory.deleteRecursively()
        }
    }
}
