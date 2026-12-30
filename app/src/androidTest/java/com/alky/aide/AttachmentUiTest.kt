package com.alky.aide

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Real Android picker and real chat transport. Run only on a disposable AVD
 * with -e attachmentProbe yes and an empty default workspace. */
class AttachmentUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private val context=run.targetContext
    private val automation get()=run.uiAutomation

    private fun capture(name:String){
        if(InstrumentationRegistry.getArguments().getString("captureSweep")!="yes")return
        SystemClock.sleep(380)
        val image=automation.takeScreenshot()
        File(context.getExternalFilesDir(null),"probe-$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG,100,it)
        }
        image.recycle()
    }

    private fun pick(name:String){
        ui.onNodeWithContentDescription("添加上下文与操作").performClick()
        ui.onNodeWithText("添加附件").performClick()
        ui.mainClock.advanceTimeBy(850)
        ui.waitForIdle()
        fun find():AccessibilityNodeInfo? {
            val root=automation.rootInActiveWindow ?: return null
            if(!root.packageName.toString().contains("documentsui",true))return null
            val matches=root.findAccessibilityNodeInfosByText(name.substringBeforeLast('.')).filter {it.isVisibleToUser}
            return matches.firstOrNull {it.text?.toString()==name}
                ?: matches.firstOrNull {it.text.toString().contains(name.substringBeforeLast('.'))}
        }
        // DocumentsUI restores its last directory for this app, including
        // trees visited when attaching a folder. The test owns two documents
        // in Downloads. Navigate there without clearing the picker's state.
        fun activate(vararg labels:String):Boolean{
            val root=automation.rootInActiveWindow ?: return false
            if(!root.packageName.toString().contains("documentsui",true))return false
            for(label in labels){
                var node:AccessibilityNodeInfo?=root.findAccessibilityNodeInfosByText(label).firstOrNull {
                    it.isVisibleToUser && (it.text?.toString()==label || it.contentDescription?.toString()==label)
                }
                while(node!=null){
                    if(node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true
                    node=node.parent
                }
            }
            return false
        }
        var previous:Rect?=null
        var drawer=false
        var located=false
        repeat(70){attempt->
            val entry=find()
            if(entry==null && attempt>=6 && !located){
                if(!drawer)drawer=activate("Show roots","显示根目录","显示存储位置")
                else located=activate("Downloads","下载","下载内容")
            }
            if(entry!=null){
                val rect=Rect().also(entry::getBoundsInScreen)
                // Wait for the system picker window to finish moving before a coordinate tap.
                if(previous!=rect){previous=rect;SystemClock.sleep(240);return@repeat}
                capture("picker")
                automation.executeShellCommand("input tap ${rect.centerX()} ${rect.centerY()}").use {
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use {stream->stream.readBytes()}
                }
                // DocumentsUI owns the resumed window. The Compose test root is
                // detached until the picker has returned to the host activity.
                ui.waitUntil(10000){automation.rootInActiveWindow?.packageName==context.packageName}
                return
            }
            SystemClock.sleep(200)
        }
        capture("picker-failure")
        error("Selected document missing in system picker")
    }

    @Test fun sharesCollectStreamsAndClipDataOnce(){
        val one=android.net.Uri.parse("content://external/a")
        val two=android.net.Uri.parse("content://external/b")
        val batch=Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM,arrayListOf(one,two)).apply {
            clipData=android.content.ClipData.newRawUri("first",one)
        }
        assertEquals(listOf(one,two),sharedDocuments(batch))
        assertEquals(listOf(one),sharedDocuments(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM,one)))
        assertTrue(runCatching {sharedDocuments(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM,android.net.Uri.parse("file:///private")))}.isFailure)
        assertTrue(runCatching {sharedDocuments(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM,"invalid"))}.isFailure)
    }

    @Test fun providerCompatibilityAndMalformedResults(){
        val primary=chatDocumentIntent()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT,primary.action)
        assertEquals("*/*",primary.type)
        assertTrue(primary.hasCategory(Intent.CATEGORY_OPENABLE))
        assertFalse(primary.hasExtra(Intent.EXTRA_MIME_TYPES))
        assertTrue(primary.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,false))
        assertEquals(Intent.ACTION_GET_CONTENT,chatDocumentIntent(true).action)
        val first=android.net.Uri.parse("content://provider/document/one")
        val second=android.net.Uri.parse("content://provider/document/two")
        val result=Intent().setData(first).apply {
            clipData=android.content.ClipData.newRawUri("one",first).apply {
                addItem(android.content.ClipData.Item(second))
            }
        }
        val ok=android.app.Activity.RESULT_OK
        assertEquals(listOf(first,second),selectedDocuments(ok,result))
        assertTrue(selectedDocuments(android.app.Activity.RESULT_CANCELED,result).isEmpty())
        assertTrue(runCatching {selectedDocuments(ok,Intent().setData(android.net.Uri.parse("file:///tmp")))}.isFailure)
        assertTrue(runCatching {selectedDocuments(ok,null)}.isFailure)
        repeat(3){result.clipData!!.addItem(android.content.ClipData.Item(android.net.Uri.parse("content://provider/document/$it")))}
        assertTrue(runCatching {selectedDocuments(ok,result)}.isFailure)
    }

    @Test fun pickSendReopen(){
        assumeTrue(Build.HARDWARE=="ranchu" && InstrumentationRegistry.getArguments().getString("attachmentProbe")=="yes")
        val prefs=context.getSharedPreferences("studio",0)
        val guide=context.getSharedPreferences("first-run",0)
        check(prefs.getString("chat","").isNullOrEmpty() && prefs.getString("url","").isNullOrEmpty())
        check(context.getSharedPreferences("projects",0).getString("active","default")=="default")
        val previous=prefs.all
        val complete=guide.getBoolean("complete",false)
        val tls=HttpsURLConnection.getDefaultSSLSocketFactory()
        val resolver=context.contentResolver
        val docs=mutableListOf<android.net.Uri>()
        fun create(name:String,mime:String,write:(java.io.OutputStream)->Unit){
            val uri=requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME,name)
                put(MediaStore.MediaColumns.MIME_TYPE,mime)
                put(MediaStore.MediaColumns.IS_PENDING,1)
            }))
            docs+=uri
            requireNotNull(resolver.openOutputStream(uri)).use(write)
            resolver.update(uri,ContentValues().apply {put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)
        }
        fun scene()=ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            create("AIDE-notes.txt","text/plain"){it.write("附件测试内容-5637".toByteArray())}
            create("AIDE-colors.png","image/png"){
                val bitmap=Bitmap.createBitmap(320,210,Bitmap.Config.ARGB_8888)
                val canvas=android.graphics.Canvas(bitmap)
                canvas.drawColor(0xff16463b.toInt())
                val paint=android.graphics.Paint().apply {color=0xff99f5c6.toInt();textSize=76f}
                canvas.drawText("AIDE",65f,132f,paint)
                bitmap.compress(Bitmap.CompressFormat.PNG,100,it)
                bitmap.recycle()
            }
            val cert=HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
            val host=HandshakeCertificates.Builder().heldCertificate(cert).build()
            val client=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
            HttpsURLConnection.setDefaultSSLSocketFactory(client.sslSocketFactory())
            MockWebServer().use {server->
                server.useHttps(host.sslSocketFactory(),false)
                server.start()
                val url=server.url("/v1").toString()
                server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"已收到文档和图片。"}}]}"""))
                prefs.edit().putString("url",url).putString("model","local-fixture").putString("chatModel","local-fixture")
                    .putString("modelEngine",ModelEngine.Native.name).putString("chatSuggestions","关")
                    .putString("taskAlerts","关").commit()
                guide.edit().putBoolean("complete",true).commit()
                repeat(2){server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"测试回复 $it"}}]}"""))}
                scene().use {
                    ui.waitForIdle()
                    pick("AIDE-notes.txt")
                    ui.waitUntil(10000){ui.onAllNodesWithContentDescription("移除设备附件 AIDE-notes.txt").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithContentDescription("移除设备附件 AIDE-notes.txt").performClick()
                    ui.onNodeWithContentDescription("移除设备附件 AIDE-notes.txt").assertDoesNotExist()
                    pick("AIDE-notes.txt")
                    ui.waitUntil(10000){ui.onAllNodesWithContentDescription("移除设备附件 AIDE-notes.txt").fetchSemanticsNodes().isNotEmpty()}
                    pick("AIDE-colors.png")
                    ui.waitUntil(10000){ui.onAllNodesWithContentDescription("移除设备附件 AIDE-colors.png").fetchSemanticsNodes().isNotEmpty()}
                    ui.waitForIdle()
                    ui.mainClock.advanceTimeBy(900)
                    ui.waitForIdle()
                    ui.onNodeWithText("添加附件").assertDoesNotExist()
                    capture("draft")
                    ui.onNodeWithContentDescription("发送").performTouchInput {click()}
                    ui.waitUntil(15000){
                        if(ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isNotEmpty())
                            ui.onNodeWithText("仅允许这次").performClick()
                        server.requestCount>0
                    }
                    val req=checkNotNull(server.takeRequest(4,TimeUnit.SECONDS))
                    val raw=req.body.readUtf8()
                    assertFalse(raw.contains("content://"))
                    assertTrue(raw.contains("附件测试内容-5637"))
                    assertTrue(raw.contains("data:image"))
                    assertTrue(JSONObject(raw).getJSONArray("messages").length()>1)
                    ui.waitUntil(10000){prefs.getString("chat","").orEmpty().contains("已收到文档和图片。")}
                    ui.waitForIdle()
                    ui.onNodeWithText("AIDE-notes.txt").assertIsDisplayed()
                    ui.onNodeWithText("AIDE-colors.png").assertIsDisplayed()
                    capture("delivered")
                }
                scene().use {
                    ui.waitForIdle()
                    ui.onNodeWithText("AIDE-colors.png").performClick()
                    ui.waitUntil(5000){ui.onAllNodesWithContentDescription("图片预览 AIDE-colors.png",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
                    ui.waitForIdle()
                    capture("restored")
                    assertFalse(prefs.getString("chat","").orEmpty().contains("data:image"))
                    assertEquals(1,server.requestCount)
                    fun sendText(text:String,expected:Int):String{
                        ui.onNodeWithContentDescription("消息").performTextInput(text)
                        ui.waitForIdle()
                        ui.onNodeWithContentDescription("发送").performTouchInput {click()}
                        ui.waitUntil(15000){
                            if(ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isNotEmpty())
                                ui.onNodeWithText("仅允许这次").performClick()
                            prefs.getString("chat","").orEmpty().contains("测试回复 $expected")
                        }
                        ui.waitForIdle()
                        return checkNotNull(server.takeRequest(3,TimeUnit.SECONDS)).body.readUtf8().also {
                            assertTrue(it.contains(text))
                            assertFalse(it.contains("content://"))
                        }
                    }
                    pick("AIDE-notes.txt")
                    ui.waitUntil(10000){ui.onAllNodesWithContentDescription("移除设备附件 AIDE-notes.txt").fetchSemanticsNodes().isNotEmpty()}
                    val combined=sendText("请检查笔记",0)
                    assertTrue(combined.contains("附件测试内容-5637"))
                    assertFalse(combined.contains("data:image"))
                    capture("combined")
                    val plain=sendText("继续说明",1)
                    assertFalse(plain.contains("附件测试内容-5637"))
                    assertFalse(plain.contains("data:image"))
                    assertEquals(3,server.requestCount)
                }
            }
        }catch(e:Throwable){
            capture("attachment-error")
            throw e
        }finally{
            HttpsURLConnection.setDefaultSSLSocketFactory(tls)
            docs.forEach {resolver.delete(it,null,null)}
            val edit=prefs.edit()
            for(key in prefs.all.keys-previous.keys)edit.remove(key)
            for((key,value) in previous)when(value){
                is String->edit.putString(key,value)
                is Boolean->edit.putBoolean(key,value)
                is Int->edit.putInt(key,value)
                is Long->edit.putLong(key,value)
            }
            edit.commit()
            guide.edit().putBoolean("complete",complete).commit()
        }
    }
}
