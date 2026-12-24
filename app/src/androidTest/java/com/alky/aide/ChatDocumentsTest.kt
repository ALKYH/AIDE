package com.alky.aide

import android.graphics.pdf.PdfDocument
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import io.noties.markwon.Markwon
import android.text.SpannableString
import android.text.style.ClickableSpan
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ChatDocumentsTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun documentContentsReachNativeAndCodexInputs() {
        val dir=File(context.filesDir,"releases").apply {mkdirs()}
        val text=File.createTempFile("attachment", ".txt",dir)
        val pdf=File.createTempFile("attachment", ".pdf",dir)
        fun inspect(file:File):DeviceChatFile {
            val uri=FileProvider.getUriForFile(context,context.packageName+".releases",file)
            return DeviceChatFile.inspect(context.contentResolver,uri)
        }
        try {
            text.writeText("附件中的独立标记")
            val doc=PdfDocument()
            try {
                doc.finishPage(doc.startPage(PdfDocument.PageInfo.Builder(80,120,1).create()))
                pdf.outputStream().use(doc::writeTo)
            } finally { doc.close() }
            val picked=listOf(inspect(text),inspect(pdf))
            val native=prepareDeviceUpload(context,picked,false).message.getJSONArray("content")
            assertEquals(text.name,picked.first().name)
            assertEquals("附件中的独立标记",native.getJSONObject(1).getString("text"))
            assertEquals(pdf.name,native.getJSONObject(3).getJSONObject("file").getString("filename"))
            val codex=prepareDeviceUpload(context,picked,true).message.getJSONArray("content")
            assertTrue(codex.getJSONObject(4).getJSONObject("image_url").getString("url").startsWith("data:image/jpeg;base64,"))
            assertFalse(codex.toString().contains("content://"))
        } finally {text.delete();pdf.delete()}
    }

    @Test fun proseAndMarkdownWebLinksOpenTheBrowser() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val targets=mutableListOf<String>()
        val monitor=object:android.app.Instrumentation.ActivityMonitor(){
            override fun onStartActivity(intent:Intent?):android.app.Instrumentation.ActivityResult? {
                if(intent?.action!=Intent.ACTION_VIEW)return null
                targets+=intent.dataString.orEmpty()
                return android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED,null)
            }
        }
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { activity ->
            lateinit var renderer:Markwon
            val ready=java.util.concurrent.CountDownLatch(1)
            activity.onActivity { host -> host.setContent { renderer=rememberChatMarkdown(); androidx.compose.runtime.SideEffect {ready.countDown()} } }
            assertTrue(ready.await(20,java.util.concurrent.TimeUnit.SECONDS))
            instrumentation.addMonitor(monitor)
            try {
                activity.onActivity { host ->
                    val view=TextView(host)
                    val styled=renderer.toMarkdown("访问 [说明](https://example.org/docs) 或 https://example.org/help")
                    styled.getSpans(0,styled.length,ClickableSpan::class.java).forEach { it.onClick(view) }
                }
            } finally { instrumentation.removeMonitor(monitor) }
        }
        assertEquals(setOf("https://example.org/docs","https://example.org/help"),targets.toSet())
    }

    @Test fun tappingAFileReferenceResolvesItsLine() {
        var opened:ReviewLocation?=null
        val rendered=linkProjectReferences(SpannableString("查看 src/屏幕.kt:42")){opened=it}
        val span=rendered.getSpans(0,rendered.length,ClickableSpan::class.java).single()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {span.onClick(TextView(context))}
        assertEquals(ReviewLocation("src/屏幕.kt",42),opened)
        assertNull(chatFileLocation("../private/file.kt#L2"))
        assertNull(chatFileLocation("content://other/file.txt"))
    }
}
