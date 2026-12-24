package com.alky.aide

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class DeviceUpload(val message:JSONObject,val files:List<SentFile>)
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
private fun thumbnailDir(context:Context)=File(context.cacheDir,"chat-thumbnails")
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

private val thumbnailName=Regex("[a-f0-9-]{36}[.]jpg")

@Composable internal fun AttachmentCard(file:SentFile){
    val context=LocalContext.current
    val colors=MaterialTheme.colorScheme
    val image by produceState<Bitmap?>(null,file.preview){
        if(thumbnailName.matches(file.preview))value=withContext(Dispatchers.IO){
            val source=File(thumbnailDir(context),file.preview)
            if(source.isFile)BitmapFactory.decodeFile(source.path) else null
        }
    }
    var expanded by remember(file){mutableStateOf(false)}
    val details=remember(file,context){
        val type=when{
            file.kind=="project"->"项目文件"
            file.kind=="selection"->"编辑器选区"
            file.kind=="application/pdf"->"PDF"
            file.kind.startsWith("image/")->"图片"
            file.kind.startsWith("text/")->"文本"
            else->"文件"
        }
        if(file.bytes<0)type else type+" · "+Formatter.formatShortFileSize(context,file.bytes)
    }
    val thumbnail=image
    val radius=RoundedCornerShape(15.dp)
    Column(Modifier.widthIn(max=268.dp).fillMaxWidth().clip(radius)
        .background(colors.surface.copy(alpha=.8f))
        .clickable(role=Role.Button){expanded=!expanded}
        .semantics {stateDescription=if(expanded)"已展开" else "已收起"}
        .padding(10.dp)){
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(colors.primary.copy(alpha=.09f)),
                contentAlignment=Alignment.Center){
                if(thumbnail!=null)Image(thumbnail.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                else Glyph(if(file.kind=="selection")"code" else "file",20,tint=colors.primary)
            }
            Column(Modifier.weight(1f)){
                Text(file.name,style=MiuixTheme.textStyles.body2,color=colors.onSurface,
                    maxLines=if(expanded)Int.MAX_VALUE else 1,overflow=TextOverflow.Ellipsis)
                Text(details,style=MiuixTheme.textStyles.footnote1,color=colors.onSurfaceVariant)
            }
            Glyph(if(expanded)"up" else "down",15,tint=colors.onSurfaceVariant)
        }
        PanelExpansion(expanded && file.bytes>=0){
            Column(Modifier.fillMaxWidth().padding(top=8.dp)){
                if(thumbnail!=null)Image(thumbnail.asImageBitmap(),"图片预览 "+file.name,
                    Modifier.fillMaxWidth().heightIn(max=205.dp).clip(RoundedCornerShape(10.dp)),contentScale=ContentScale.Fit)
                else Text(file.kind+" · "+file.bytes+" B",
                    style=MiuixTheme.textStyles.footnote1,color=colors.onSurfaceVariant)
            }
        }
    }
}
