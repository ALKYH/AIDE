package com.alky.aide

import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.content.edit
import com.android.apksig.ApkVerifier
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

private val Workspace.analysisFolder get() = File(projectDir, "analysis")
internal val Workspace.decodedApk get() = File(analysisFolder, "apktool.zip")
internal val Workspace.rebuiltApk get() = File(artifact.parentFile, "rebuilt.apk")
internal val Workspace.hasSplits get() = File(analysisFolder, "part-001.apk").exists()
internal fun Workspace.rebuildTransfer(id:String) = File(
    context.externalMediaDirs.firstOrNull() ?: error("共享存储不可用"), "apk-rebuild/${UUID.fromString(id)}")

private fun safeArchiveName(path:String):Boolean = path.isNotEmpty() && !path.contains('\\') &&
    path.none { it.isISOControl() } && path.split('/').none { it.isEmpty() || it=="." || it==".." }

internal fun editableApkPath(path:String):Boolean {
    if (!safeArchiveName(path) || path.length>512) return false
    if (path=="AndroidManifest.xml") return true
    val folder=path.substringBefore('/')
    val ext=path.substringAfterLast('.',"").lowercase()
    return when {
        folder.matches(Regex("smali(?:_classes[0-9]+)?")) -> ext=="smali"
        folder in setOf("res","assets") -> ext in setOf("xml","html","htm","css","js","txt","json","svg","csv","md","properties","yaml","yml")
        else -> false
    }
}
private const val editLimit=512*1024
internal fun Workspace.editableApkFiles():List<String> = ZipFile(decodedApk).use { zip ->
    (zip.entries().asSequence().filter { !it.isDirectory && it.size in 0..editLimit.toLong() && editableApkPath(it.name) }
        .map { it.name }.toList()+names().filter(::editableApkPath)).distinct().sorted()
}

internal fun Workspace.readApkEdit(path:String):String {
    require(editableApkPath(path))
    if(file(path).isFile) return readSource(path)
    return ZipFile(decodedApk).use { zip ->
        val entry=requireNotNull(zip.getEntry(path))
        require(entry.size in 0..editLimit.toLong())
        val bytes=zip.getInputStream(entry).use { it.readBytes() }
        require(bytes.none { it==0.toByte() }) { "请选择 UTF-8 文本资源" }
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }
}

internal fun Workspace.saveApkEdit(path:String,content:String) {
    require(editableApkPath(path) && content.toByteArray().size<=editLimit) { "请选择 512 KiB 以内的文本资源或 Smali" }
    write(path,content)
    if(preferences.getString("rebuildState","") in setOf("installed","stopped"))
        preferences.edit { putString("rebuildState","editable");putString("rebuildMessage","修改已保存") }
}

// An empty resource table has no package ID. Apktool records it as package 0
// with an empty name, which makes aapt2 attempt to link an unnamed shared library.
private fun Workspace.emptyResourceTable():Boolean =
    ZipFile(File(analysisFolder,"part-000.apk")).use { zip ->
        val entry=zip.getEntry("resources.arsc") ?: return@use false
        if(entry.size<12) return@use false
        val header=ByteArray(12)
        java.io.DataInputStream(zip.getInputStream(entry)).use { it.readFully(header) }
        val table=java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        table.getShort(0).toInt()==2 && table.getShort(2).toInt()==12 && table.getInt(8)==0
    }

private fun Workspace.snapshotForBuild(target:File) {
    val changed=names().filter(::editableApkPath).toMutableSet()
    ZipFile(decodedApk).use { original ->
        ZipOutputStream(target.outputStream().buffered()).use { out ->
            fun append(name:String,source:InputStream) {
                source.use { out.putNextEntry(ZipEntry(name));it.copyTo(out);out.closeEntry() }
            }
            original.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
                append(entry.name,if(changed.remove(entry.name)) file(entry.name).inputStream() else original.getInputStream(entry))
            }
            changed.forEach { append(it,file(it).inputStream()) }
        }
    }
}

private fun InputStream.copyAndHash(to:File?=null):String = use { source ->
    val digest=MessageDigest.getInstance("SHA-256")
    DigestInputStream(source,digest).use { stream ->
        if(to!=null) to.outputStream().buffered().use { stream.copyTo(it) }
        else { val buffer=ByteArray(65536); while(stream.read(buffer)>=0) { /* digest on read */ } }
    }
    digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun Workspace.beginApkRebuild(decode:Boolean) {
    check(!hasSplits) { "此项目含分包，回编译需要独立 APK" }
    check(context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED) { "请授权 Termux 命令权限" }
    val prefs=preferences
    val id=UUID.randomUUID().toString()
    val dir=rebuildTransfer(id)
    synchronized(prefs) {
        check(prefs.getString("rebuildState","") !in setOf("decoding","building","installing")) { "已有任务正在进行" }
        check(dir.mkdirs())
        prefs.edit(commit=true) {
            putString("rebuildId",id);putString("rebuildState",if(decode)"decoding" else "building")
            putString("rebuildMessage",if(decode)"正在解码资源和 Smali…" else "正在回编译资源和 DEX…")
            putLong("rebuildStarted",System.currentTimeMillis())
        }
    }
    try {
        val toolHash=ToolDownloads.open(context,OptionalTool.APKTOOL).copyAndHash(File(dir,"apktool.jar"))
        val input=File(dir,"input")
        val inputHash=if(decode) File(analysisFolder,"part-000.apk").inputStream().copyAndHash(input)
            else {snapshotForBuild(input);input.inputStream().copyAndHash()}
        val script=context.assets.open("apk-rebuild.sh").bufferedReader().use {it.readText()}
        val mode=if(decode)"decode" else "build"
        val path=dir.path.replace("'","'\"'\"'")
        val emptyTable=if(!decode && emptyResourceTable()) 1 else 0
        dispatchTermux(id,"set -- '$path' $mode $inputHash $toolHash $emptyTable\n"+script,false,"Apktool",callbackHost="apk-rebuild")
    } catch(e:Exception) {
        dir.deleteRecursively()
        prefs.edit(commit=true){putString("rebuildState","failed");putString("rebuildMessage",e.localizedMessage)}
        throw e
    }
}

private fun validateDecoded(file:File) = ZipFile(file).use { zip ->
    require(zip.size() in 1..120000 && zip.getEntry("apktool.yml")!=null && zip.getEntry("AndroidManifest.xml")!=null)
    val names=HashSet<String>()
    var bytes=0L
    for(entry in zip.entries()) {
        require(safeArchiveName(entry.name.removeSuffix("/")) && names.add(entry.name) && entry.size>=0)
        bytes+=entry.size
        require(bytes<=1536L*1024*1024) { "解码项目过大" }
    }
}

internal fun Workspace.finishApkRebuild(id:String,result:Bundle?) {
    val prefs=preferences
    val dir=rebuildTransfer(id)
    val raw=File(analysisFolder,"$id.tmp")
    val signed=File(rebuiltApk.parentFile,"$id.signed")
    fun current() = prefs.getString("rebuildId","")==id && prefs.getString("rebuildState","") in setOf("decoding","building")
    try {
        if(!current()) return
        val output=result?.getString("stdout").orEmpty().trim()
        val log=File(dir,"rebuild.log").takeIf {it.isFile}?.let { file ->
            java.io.RandomAccessFile(file,"r").use { r ->
                val size=minOf(r.length(),65536).toInt();r.seek(r.length()-size)
                ByteArray(size).also(r::readFully).toString(Charsets.UTF_8)
            }
        }.orEmpty()
        val detail=listOf(log,result?.getString("errmsg"),result?.getString("stderr")).filterNot {it.isNullOrBlank()}.joinToString("\n")
        File(analysisFolder,"rebuild.log").writeText(detail)
        val hash=Regex("APKTOOL_OK ([a-f0-9]{64})").matchEntire(output)?.groupValues?.get(1)
        check(result?.getInt("exitCode",-1)==0 && hash!=null) { detail.takeLast(1100).ifBlank {"Termux 未返回构建结果"} }
        val received=File(dir,"result")
        require(received.length() in 1..512L*1024*1024 && received.inputStream().copyAndHash(raw)==hash) { "构建产物摘要校验失败" }
        val decode=prefs.getString("rebuildState","")=="decoding"
        if(decode) validateDecoded(raw) else {
            val pkg=context.packageManager.getPackageArchiveInfo(raw.path,0) ?: error("回编译的 APK 清单无效")
            val minSdk=requireNotNull(pkg.applicationInfo).minSdkVersion
            sign(raw,signed,minSdk,align=true)
            check(ApkVerifier.Builder(signed).setMinCheckedPlatformVersion(minSdk).build().verify().isVerified) { "APK 签名校验失败" }
            prefs.edit(commit=true) { putString("rebuiltPackage",pkg.packageName) }
        }
        synchronized(prefs) {
            if(!current()) return
            if(decode) android.system.Os.rename(raw.path,decodedApk.path) else android.system.Os.rename(signed.path,rebuiltApk.path)
            prefs.edit(commit=true) {
                putString("rebuildState",if(decode)"editable" else "ready")
                putString("rebuildMessage",if(decode)"工作区已就绪" else "APK 已签名并校验，等待安装")
            }
        }
    } catch(e:Exception) {
        if(current()) prefs.edit(commit=true){putString("rebuildState","failed");putString("rebuildMessage",e.localizedMessage)}
    } finally {
        raw.delete();signed.delete();dir.deleteRecursively()
        if(prefs.getString("rebuildId","")==id)TaskAlerts.built(context,prefs.getString("rebuildState","") in setOf("ready","editable"),"APK 工作区任务")
    }
}
