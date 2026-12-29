package com.alky.aide

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkSigningBlockNotFoundException
import com.android.apksig.apk.ApkUtils
import com.android.apksig.util.DataSources
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text

private const val unsignedSuffix="-unsigned.apk"

private fun Workspace.signedOutput(raw:File):File {
    val root=requireNotNull(repoArtifactDirectory())
    require(raw.name.endsWith(unsignedSuffix) && raw.toPath().startsWith(root.toPath())){"请选择当前仓库未签名的 APK"}
    val dest=requireNotNull(repoSignedDirectory()).resolve(raw.relativeTo(root))
    return dest.resolveSibling(raw.name.removeSuffix(unsignedSuffix)+"-signed.apk")
}

private fun Workspace.privateRelease(file:File):Boolean {
    val base=requireNotNull(artifact.parentFile)
    return file.isFile && file.toPath().startsWith(base.toPath()) &&
        file.canonicalFile==context.filesDir.canonicalFile.resolve(file.relativeTo(context.filesDir))
}

// Both list_artifacts and the chat picker use only current job pointers. Never
// discover old builds by walking the entire releases directory.
internal fun Workspace.chatArtifacts():List<File> {
    if(preferences.getString("projectType","")=="apk")return listOfNotNull(rebuiltApk.takeIf {privateRelease(it)})
    return buildList<File> {
        for(raw in repoApks()){
            if(!privateRelease(raw))continue
            val signed=if(raw.name.endsWith(unsignedSuffix))signedOutput(raw).takeIf {privateRelease(it)} else null
            add(signed ?: raw)
        }
        for(key in listOf("lastSignedJob","lastDebugJob")){
            val id=preferences.getString(key,null) ?: continue
            val apk=runCatching {chatRelease(id)}.getOrNull() ?: continue
            if(privateRelease(apk))add(apk)
        }
        if(readyToInstall && privateRelease(artifact))add(artifact)
    }.distinct()
}

private fun Workspace.artifactLabel(apk:File):String {
    if(apk==artifact)return "轻量构建 · "+apk.name
    if(apk==rebuiltApk)return "回编译 · "+apk.name
    if(apk.name.startsWith("chat-") && apk.parentFile==artifact.parentFile){
        val debug=apk.name=="chat-"+preferences.getString("lastDebugJob",null)+".apk"
        return if(debug)"Gradle · Debug" else "Gradle · Release"
    }
    return apk.relativeTo(requireNotNull(artifact.parentFile)).invariantSeparatorsPath.substringAfter('/')
}

private data class CheckedApk(val file:File,val digest:String,val manifest:String,val minSdk:Int,val verified:Boolean)

// An invalid or damaged signature must not be replaced based on a filename.
private fun File.hasNoSigningData():Boolean {
    RandomAccessFile(this,"r").use {input->
        try{ApkUtils.findApkSigningBlock(DataSources.asDataSource(input));return false}
        catch(_:ApkSigningBlockNotFoundException){ /* unsigned APKs have no v2/v3 block */ }
    }
    val signatures=setOf("SF","RSA","DSA","EC")
    return ZipFile(this).use {zip->
        zip.entries().asSequence().none {entry->
            val name=entry.name.uppercase()
            name.startsWith("META-INF/") && (name.substringAfterLast('.',"") in signatures || name.startsWith("META-INF/SIG-"))
        }
    }
}

private fun Workspace.checkCurrent(apk:File,expected:String?=null):String {
    check(apk in chatArtifacts()){"产物已更新，请重新选择"}
    val base=requireNotNull(artifact.parentFile)
    ApkInspection.checkFile(base,apk.relativeTo(base).path,apk)
    val digest=apkFileSha256(apk)
    check(expected==null || digest==expected){"APK 已变化，请重新查看"}
    if(apk==artifact)check(readyToInstall && digest==previewFileDigest(previewReceipt())){"轻量构建回执不匹配，请重新构建"}
    return digest
}

private fun Workspace.inspectArtifact(apk:File):CheckedApk {
    val digest=checkCurrent(apk)
    val pm=context.packageManager
    val pkg=pm.getPackageArchiveInfo(apk.path,0) ?: error("无法读取 APK 清单")
    require(pkg.packageName!=context.packageName){"不能将 AIDE 自身作为项目安装包"}
    val min=requireNotNull(pkg.applicationInfo).minSdkVersion
    val result=ApkVerifier.Builder(apk).setMinCheckedPlatformVersion(min).build().verify()
    if(!result.isVerified){
        require(apk.name.endsWith(unsignedSuffix) && repoArtifactDirectory()?.let {apk.toPath().startsWith(it.toPath())}==true &&
            pm.getPackageArchiveInfo(apk.path,PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo==null &&
            apk.hasNoSigningData()){"APK 签名未通过校验"}
    }
    val label=pkg.packageName+" · "+pkg.versionName.orEmpty().take(80)+" ("+pkg.longVersionCode+")"
    return CheckedApk(apk,digest,label,min,result.isVerified)
}

private fun Workspace.signArtifact(item:CheckedApk):File {
    require(!item.verified)
    checkCurrent(item.file,item.digest)
    val target=signedOutput(item.file)
    val dir=requireNotNull(target.parentFile)
    require(dir.canonicalFile==context.filesDir.canonicalFile.resolve(dir.relativeTo(context.filesDir))){"签名目录无效"}
    check(dir.isDirectory || dir.mkdirs()){"无法创建签名目录"}
    val temp=File.createTempFile("sign-",".tmp",dir)
    try {
        sign(item.file,temp,item.minSdk)
        check(ApkVerifier.Builder(temp).setMinCheckedPlatformVersion(item.minSdk).build().verify().isVerified){"本机签名校验失败"}
        checkCurrent(item.file,item.digest)
        android.system.Os.rename(temp.path,target.path)
        return target
    }finally{temp.delete()}
}

@Composable internal fun ChatArtifactsDialog(ws:Workspace,close:()->Unit,install:(File)->Unit){
    var files by remember(ws){mutableStateOf<List<File>?>(null)}
    var selected by remember(ws){mutableStateOf<File?>(null)}
    var info by remember(ws){mutableStateOf<CheckedApk?>(null)}
    var message by remember(ws){mutableStateOf("")}
    var busy by remember(ws){mutableStateOf(false)}
    var exporting by remember(ws){mutableStateOf<CheckedApk?>(null)}
    val scope=rememberCoroutineScope()
    fun action(block:suspend ()->Unit){
        if(busy)return
        busy=true
        message=""
        scope.launch {
            try{block()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.localizedMessage ?: "操作失败"}
            finally{busy=false}
        }
    }
    LaunchedEffect(ws){
        try{
            val available=withContext(Dispatchers.IO){ws.chatArtifacts()}
            files=available
            selected=available.firstOrNull()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){message=e.localizedMessage ?: "读取产物失败"}
    }
    LaunchedEffect(ws,selected){
        val apk=selected ?: return@LaunchedEffect
        info=null
        message=""
        try{info=withContext(Dispatchers.IO){ws.inspectArtifact(apk)}}
        catch(e:CancellationException){throw e}
        catch(e:Exception){message=e.localizedMessage ?: "APK 校验失败"}
    }
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")){uri->
        val item=exporting
        exporting=null
        if(uri!=null && item!=null)action {
            withContext(Dispatchers.IO){
                require(uri.scheme=="content"){"请选择可写入的文档"}
                ws.checkCurrent(item.file,item.digest)
                item.file.inputStream().use {input->
                    requireNotNull(ws.context.contentResolver.openOutputStream(uri,"wt")).use {output->input.copyTo(output)}
                }
            }
            message="已导出 APK"
        }
    }
    val enabled=!busy && exporting==null
    WorkspaceDialog(close,"构建产物",text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            val list=files
            val apk=selected
            val item=info?.takeIf {it.file==apk}
            if(list==null && message.isBlank())Text("读取 APK…",style=workspaceMeta())
            if(list!=null && list.isEmpty())SettingsInfo("暂无 APK","请在对话中构建项目","files")
            if(list!=null && apk!=null){
                if(list.size>1){
                    val labels=remember(list){list.mapIndexed {i,file->(i+1).toString()+" · "+ws.artifactLabel(file)}}
                    SettingsChoice("选择 APK",labels,labels[list.indexOf(apk)],enabled=enabled){selected=list[labels.indexOf(it)]}
                }
                SettingsInfo(ws.artifactLabel(apk),item?.manifest ?: if(message.isBlank())"正在校验签名…" else "无法使用","file")
            }
            if(item!=null && item.verified){
                Text("签名已验证",style=workspaceMeta())
                FlowRow(horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                    WorkbenchButton({
                        exporting=item
                        try{exporter.launch(item.file.name)}
                        catch(e:Exception){exporting=null;message="无法打开文件选择器"}
                    },enabled=enabled){Text("导出 APK")}
                    WorkbenchButton({
                        action {
                            withContext(Dispatchers.IO){ws.checkCurrent(item.file,item.digest)}
                            install(item.file)
                            close()
                        }
                    },enabled=enabled,emphasis=WorkbenchEmphasis.Primary){Text("安装 APK")}
                }
                val settings=ws.context.getSharedPreferences("studio",0)
                val modeName by pref(settings,"deviceMode",DeviceMode.STANDARD.name)
                val deviceMode=DeviceMode.from(modeName)
                if(deviceMode!=DeviceMode.STANDARD)ProjectLogButton(ws,item.file,deviceMode)
            }else if(item!=null){
                Text("使用本机 AIDE 密钥签名并保留原始 APK。",style=workspaceMeta())
                WorkbenchButton({
                    action {
                        val signed=withContext(Dispatchers.IO){ws.signArtifact(item)}
                        files=files?.map {if(it==item.file)signed else it}
                        selected=signed
                    }
                },enabled=enabled,emphasis=WorkbenchEmphasis.Primary){Text("签名 APK")}
            }
            if(message.isNotBlank())Text(message,style=workspaceMeta())
        }
    },confirmButton={WorkbenchButton(close){Text("关闭")}})
}
