package com.alky.aide

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class DeviceUpload(
    val message:JSONObject,val files:List<SentFile>,val inputs:Map<String,ByteArray> = emptyMap(),
    val localFiles:Map<String,File> = emptyMap()
):AutoCloseable {
    // Mixed selections may include large APKs available for static inspection only.
    val pythonFiles:Map<String,File> get(){
        var remaining=localPythonLimit-inputs.values.sumOf {it.size.toLong()}
        return localFiles.filterValues {file->
            val bytes=file.length()
            val allowed=bytes in 1..remaining
            if(allowed)remaining-=bytes
            allowed
        }
    }
    private var claimed=false
    fun claim(job:kotlinx.coroutines.Job){
        claimed=true
        job.invokeOnCompletion {close()}
    }
    fun discardUnused(){if(!claimed)close()}
    override fun close(){localFiles.values.forEach {it.delete()}}
}
internal data class SentFile(val name:String,val kind:String,val bytes:Long=-1,val preview:String=""){
    val label:String get(){
        val fence="`".repeat(1+(Regex("`+").findAll(name).maxOfOrNull {it.value.length} ?: 0))
        return "$fence $name $fence"
    }
}

internal data class AttachmentReceipt(val files:List<SentFile>,val onlyFiles:Boolean){
    val suffix=files.joinToString("、",prefix="\n附件："){it.label}

    // The transcript remains readable in history and forks. The private index
    // holds display metadata only, never a URI, file body or permission grant.
    fun save(prefs:SharedPreferences,thread:String,offset:Int){
        val list=JSONArray()
        files.forEach {list.put(JSONArray().put(it.name).put(it.kind).put(it.bytes).put(it.preview))}
        prefs.edit().putString("attachments.$thread.$offset",JSONObject().put("only",onlyFiles).put("files",list).toString()).apply()
    }

    companion object {
        fun read(prefs:SharedPreferences,thread:String,offset:Int,body:String):AttachmentReceipt? {
            if(!body.contains("\n附件："))return null
            val encoded=prefs.getString("attachments.$thread.$offset",null) ?: return null
            return runCatching {
                val record=JSONObject(encoded)
                val list=record.getJSONArray("files")
                val files=List(list.length()){i->
                    val entry=list.getJSONArray(i)
                    SentFile(entry.getString(0),entry.getString(1),entry.getLong(2),entry.getString(3))
                }
                AttachmentReceipt(files,record.getBoolean("only")).takeIf {body.endsWith(it.suffix)}
            }.getOrNull()
        }
    }
}

// Keep only a small, bounded cache of sampled images. Eviction or an invalid
// image falls back to the file icon without affecting delivery of the payload.
internal fun thumbnailDir(context:Context)=File(context.cacheDir,"chat-thumbnails")
internal fun cacheChatThumbnail(context:Context,bytes:ByteArray):String {
    return try {
        val options=BitmapFactory.Options().apply {inJustDecodeBounds=true;inSampleSize=1}
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
        val edge=maxOf(options.outWidth,options.outHeight)
        if(edge<=0 || edge>65536)return ""
        while(edge/options.inSampleSize>320)options.inSampleSize*=2
        options.inJustDecodeBounds=false
        val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options) ?: return ""
        try {
            val dir=thumbnailDir(context).apply {mkdirs()}
            val file=File(dir,UUID.randomUUID().toString()+".jpg")
            if(!file.outputStream().use {bitmap.compress(Bitmap.CompressFormat.JPEG,80,it)}){
                file.delete()
                return ""
            }
            var used=0L
            dir.listFiles()?.sortedByDescending {it.lastModified()}?.forEach {
                used+=it.length()
                if(used>4L*1024*1024)it.delete()
            }
            file.name
        }finally {bitmap.recycle()}
    }catch(_:Exception){""}
}
