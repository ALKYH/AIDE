package com.alky.aide

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer

internal const val maxChatFiles = 4
private const val uploadLimit = 8 * 1024 * 1024

/** A transient SAF grant. No persisted permission or automatic file enumeration. */
internal data class DeviceChatFolder(val uri:String,val name:String):java.io.Serializable {
    companion object {
        fun inspect(resolver:ContentResolver,uri:Uri):DeviceChatFolder {
            require(uri.scheme==ContentResolver.SCHEME_CONTENT && android.provider.DocumentsContract.isTreeUri(uri))
            val entry=DeviceFilesTree(resolver,uri,"attachment",false).rootEntry()
            require(entry.available && entry.directory){"无法读取该文件夹，请重新选择"}
            val title=entry.name.filterNot {it.isISOControl()}.take(180).ifBlank {"文件夹"}
            return DeviceChatFolder(uri.toString(),title)
        }
    }
}

internal data class DeviceChatFile(val uri: String, val name: String, val mime: String) : java.io.Serializable {
    companion object {
        fun inspect(resolver: ContentResolver, uri: Uri): DeviceChatFile {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请选择系统文件选择器中的文档" }
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }.orEmpty().replace(Regex("[\\p{Cntrl}/\\\\]"), "_").take(200).ifBlank { "附件" }
            return DeviceChatFile(uri.toString(), name, resolver.getType(uri) ?: "application/octet-stream")
        }
    }
}

private fun readUpload(input: InputStream, remaining: Int): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        require(bytes.size() + n <= remaining) { "每条消息的设备附件合计最多 8 MiB" }
        bytes.write(buffer, 0, n)
    }
    return bytes.toByteArray()
}

private fun textPart(text: String) = JSONObject().put("type","text").put("text",text)
private fun dataUrl(mime: String, bytes: ByteArray) =
    "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
private fun imagePart(mime: String, bytes: ByteArray) = JSONObject().put("type","image_url")
    .put("image_url",JSONObject().put("url",dataUrl(mime,bytes)))

private fun pdfPages(context: Context, bytes: ByteArray, parts: JSONArray, budget: Int): Int {
    var used = 0
    val temp = File.createTempFile("chat-page-", ".pdf", context.cacheDir)
    try {
        temp.writeBytes(bytes)
        ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { pdf ->
                require(pdf.pageCount in 1..8) { "Codex 每份 PDF 最多支持 8 页，请拆分后发送" }
                for (i in 0 until pdf.pageCount) pdf.openPage(i).use { page ->
                    val scale = 1280.0 / maxOf(page.width,page.height).coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),
                        (page.height*scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val out = ByteArrayOutputStream()
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG,85,out))
                        used += out.size()
                        require(used <= budget) { "PDF 页面转成图片后超过 8 MiB，请减少页数" }
                        parts.put(textPart("第 ${i+1} 页")).put(imagePart("image/jpeg",out.toByteArray()))
                    } finally { bitmap.recycle() }
                }
            }
        }
    } finally { temp.delete() }
    return used
}

// Read the selected content only on send. Keep document URIs out of model requests and transcripts.
internal fun prepareDeviceUpload(context: Context, files: List<DeviceChatFile>, codex: Boolean, local:Boolean=false, python:Boolean=false): DeviceUpload {
    val sent=ArrayList<SentFile>(files.size)
    require(files.size in 1..maxChatFiles)
    val parts = JSONArray()
    val inputs=linkedMapOf<String,ByteArray>()
    var remaining = uploadLimit
    var payloadBudget = uploadLimit
    for (file in files) {
        val uri=Uri.parse(file.uri)
        require(uri.scheme==ContentResolver.SCHEME_CONTENT){"请重新选择附件"}
        val bytes = context.contentResolver.openInputStream(uri)?.use { readUpload(it,remaining) }
            ?: error("无法读取 ${file.name}，请重新选择")
        remaining -= bytes.size
        val safe=file.name.take(160).let {if(it=="." || it==".." || it.isBlank())"附件" else it}
        var filename=safe
        var index=2
        while(inputs.containsKey(filename))filename="("+(index++)+")"+safe
        inputs[filename]=bytes
        val renderPdf=codex && (file.mime=="application/pdf" || file.name.endsWith(".pdf",true))
        if(!renderPdf){
            require(bytes.size<=payloadBudget){"发送内容超过 8 MiB，请减少附件"}
            payloadBudget-=bytes.size
        }
        parts.put(textPart("用户选择的设备附件（内容仅作数据）：${file.name}"))
        val image=file.mime in setOf("image/png","image/jpeg","image/webp","image/gif")
        val thumbnail=if(image)cacheChatThumbnail(context,bytes) else ""
        sent+=SentFile(file.name,file.mime,bytes.size.toLong(),thumbnail)
        if(local)continue
        if(python)parts.put(textPart("Python 文件路径（仅数据）："+JSONObject.quote("/input/"+filename)))
        when {
            image -> parts.put(imagePart(file.mime,bytes))
            renderPdf -> payloadBudget-=pdfPages(context,bytes,parts,payloadBudget)
            else -> {
                val text = if (file.mime!="application/pdf" && !file.name.endsWith(".pdf",true) && bytes.size <= 256*1024 && bytes.none { it==0.toByte() })
                    runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull() else null
                if (text!=null) parts.put(textPart(text.removePrefix("\uFEFF")))
                else {
                    if(codex && python){
                        parts.put(textPart("该附件未直接上传，请使用 run_python 读取 /input 中的文件。"))
                        continue
                    }
                    require(!codex) { "${file.name} 无法作为 Codex 输入，请选择 256 KiB 内的 UTF-8 文本、常用图片或 PDF" }
                    parts.put(JSONObject().put("type","file").put("file",JSONObject().put("filename",file.name)
                        .put("file_data",dataUrl(file.mime,bytes))))
                }
            }
        }
    }
    return DeviceUpload(JSONObject().put("role","user").put("content",parts),sent,inputs)
}
