package com.alky.aide

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri

// A single MIME wildcard is sufficient. Some system pickers try to parse a
// second wildcard in EXTRA_MIME_TYPES as a list of concrete file extensions.
internal fun chatDocumentIntent(fallback:Boolean=false)=
    Intent(if(fallback)Intent.ACTION_GET_CONTENT else Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

internal fun selectedDocuments(code:Int,data:Intent?):List<Uri>{
    if(code!=Activity.RESULT_OK)return emptyList()
    requireNotNull(data){"文件选择器未返回文档"}
    val files=linkedSetOf<Uri>()
    fun add(uri:Uri?){
        if(uri==null)return
        require(uri.scheme==ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrEmpty() &&
            uri.toString().length<=8192){"请选择可读取的设备文件"}
        files.add(uri)
        require(files.size<=maxChatFiles){"每条消息最多选择 4 个设备文件"}
    }
    add(data.data)
    data.clipData?.let {clip->
        for(index in 0 until clip.itemCount)add(clip.getItemAt(index)?.uri)
    }
    require(files.isNotEmpty()){"请选择系统文件选择器中的文档"}
    return files.toList()
}

/** Read metadata only after the activity owns the grant. A share never sends a message. */
@Suppress("DEPRECATION")
internal fun sharedDocuments(intent:Intent):List<Uri>{
    require(intent.action==Intent.ACTION_SEND || intent.action==Intent.ACTION_SEND_MULTIPLE)
    val files=linkedSetOf<Uri>()
    fun add(uri:Uri){
        require(uri.scheme=="content" && !uri.authority.isNullOrBlank() && uri.userInfo==null &&
            uri.toString().length<=8192){"仅支持由其他应用共享的文档"}
        files+=uri
        require(files.size<=maxChatFiles){"一次最多分享 4 个文件"}
    }
    if(intent.hasExtra(Intent.EXTRA_STREAM)){
        if(intent.action==Intent.ACTION_SEND_MULTIPLE){
            val streams=requireNotNull(intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
            streams.forEach(::add)
        }else add(requireNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)))
    }
    intent.clipData?.let {clip->for(i in 0 until clip.itemCount)clip.getItemAt(i).uri?.let(::add)}
    return files.toList()
}

internal suspend fun inspectShared(context:android.content.Context,uris:List<Uri>)=
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
        uris.map {uri->
            val authority=checkNotNull(uri.authority)
            val owner=context.packageManager.resolveContentProvider(authority,0)?.applicationInfo?.uid
            require(owner!=android.os.Process.myUid() && !authority.startsWith(context.packageName+".")){"请从外部应用选择文件"}
            require(context.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION)==android.content.pm.PackageManager.PERMISSION_GRANTED){"分享未包含读取授权，请从＋中选择文件"}
            DeviceChatFile.inspect(context.contentResolver,uri)
        }
    }
