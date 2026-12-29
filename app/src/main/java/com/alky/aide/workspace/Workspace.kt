package com.alky.aide

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.android.apksig.ApkSigner
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.*
import kotlin.concurrent.write

internal data class OpenProject(val workspace:Workspace,val path:String,val source:String,val draft:DeviceDraft?=null,
    val timeline:ChatTimeline=ChatTimeline(workspace.preferences))

// Called on IO. Prefer the stored file, then the selected or previously discovered Gradle root.
internal fun openProject(context:Context,id:String,snapshot:TranscriptSnapshot?=null):OpenProject {
    val ws=Workspace(context,id)
    fun ready(path:String,source:String,draft:DeviceDraft?=null):OpenProject {
        val timeline=ChatTimeline(ws.preferences,snapshot=snapshot)
        val opened=OpenProject(ws,path,source,draft,timeline)
        if(FlowRuns.runningProject!=id)timeline.interruptOrphans()
        val text=ws.preferences.getString("chat","").orEmpty()
        if(text.isNotBlank())timeline.groups.read(timeline.rows.read(text,false),timeline::toolKind)
        return opened
    }
    if(ws.isDeviceProject){
        val journal=DeviceJournal(DeviceFiles(ws))
        journal.recover()
        val draft=DeviceDraftStore(ws).load()
        if(draft!=null)return ready(draft.path,draft.text,draft)
        val path=ws.preferences.getString("lastFile","").orEmpty().takeUnless {it.startsWith("home/")}.orEmpty()
        val text=if(path.isEmpty())null else runCatching {journal.text(path)}.getOrNull()
        return ready(if(text==null)"" else path,text.orEmpty())
    }
    val saved=ws.preferences.getString("lastFile",null)?.takeIf {
        it.isEmpty() || runCatching {ws.file(it).isFile}.getOrDefault(false)
    }
    val path=saved ?: if(ws.isRepository){
        // Imports without Gradle are probed asynchronously by the host.
        ws.gradleEntryFile(search=!ws.preferences.getBoolean("importedWithoutGradle",false)) ?: "README.md"
    }else when {
        ws.file("README.md").isFile && ws.isGeneral->"README.md"
        ws.file("index.html").isFile->"index.html"
        ws.file("README.md").isFile->"README.md"
        else->""
    }
    return ready(path,if(path.isEmpty())"" else runCatching {ws.readSource(path)}.getOrDefault(""))
}

class Workspace(val context: Context, val projectId:String = "default") {
    internal val projectDir = privateProjectDir(context,projectId).apply { mkdirs() }
    val preferences = context.getSharedPreferences(projectPrefs(projectId), Context.MODE_PRIVATE)
    internal val checkoutLock=java.util.concurrent.locks.ReentrantReadWriteLock()
    private val buildCache by lazy { File(context.cacheDir,"builds/$projectId").apply { mkdirs() } }
    private val unopened = !WorkspaceStorage.prefs(context).getBoolean("opened.$projectId",false)
    val root = WorkspaceStorage.open(context,projectId)
    internal val isHello get() = preferences.getString("projectType","")=="hello"
    internal val isGeneral get() = isHello || preferences.getString("projectType","")=="general"
    val artifact by lazy { File(File(context.filesDir,if(projectId=="default") "releases" else "releases/$projectId").apply { mkdirs() }, "作品.apk") }
    private val currentBuild = File(projectDir,"current-build")
    val readyToInstall get() = artifact.isFile && currentBuild.isFile

    // Older builds use an empty marker. Never infer verification for those.
    internal fun previewReceipt():String {
        if(!readyToInstall || currentBuild.length() !in 1..8192L)return ""
        return try {currentBuild.readText()}catch(_:java.io.IOException){""}
    }
    val hasPreviousBuild get() = artifact.isFile || (projectId=="default" && File(context.filesDir,"作品.apk").isFile)
    val isRepository get() = File(root,".git").isDirectory
    init {
        val type=preferences.getString("projectType","").orEmpty()
        val fresh=unopened && !isRepository && type!="apk" && root.list()?.isEmpty()==true
        if(fresh && projectId=="default" && type.isEmpty()){
            check(preferences.edit().putString("projectType","hello").putString("scheme.selection",unboundScheme)
                .putString("lastFile","README.md").commit())
            context.getSharedPreferences("projects",Context.MODE_PRIVATE).edit()
                .putString("label.default","Hello World").apply()
            write("README.md",helloReadme)
            write("tasks.md",helloTasks)
        }
        // Templates are seeded once. Reopening a workspace must never resurrect a deleted file.
        val web=fresh && type=="web"
        if (web && !File(root,"index.html").exists()) write("index.html", """<!doctype html><html lang="zh"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><link rel="stylesheet" href="style.css"><main><h1>我的第一个应用</h1><p id="count">今天的灵感，从这里开始。</p><button onclick="document.querySelector('#count').textContent='已记录 ' + ++n + ' 次灵感'">记录灵感</button></main><script>let n=0</script></html>""")
        if (web && !File(root,"style.css").exists()) write("style.css","body{background:#f3f1fa;color:#282533;font:17px sans-serif;margin:24px}main{margin-top:18vh}button{background:#62528c;color:white;border:0;border-radius:28px;padding:16px 24px;font-size:16px}")
    }
    fun file(name:String):File {
        require(name.length in 1..512 && name.none { it.isISOControl() || it.code==92 } &&
            name.split('/').none { it.isBlank() || it=="." || it==".." || it.equals(".git",true) }) { "请输入项目内的有效文件路径" }
        val target = File(root,name).canonicalFile
        require(target.path.startsWith(root.canonicalPath + File.separator))
        require(target.relativeTo(root.canonicalFile).invariantSeparatorsPath.split('/').none {it.equals(".git",true)}){"不能编辑 Git 内部文件"}
        return target
    }
    internal fun entries()=root.walkTopDown().onEnter {it==root || it.isWorkspaceEntry()}
        .filter {it!=root && it.isWorkspaceEntry()}
    fun names()=entries().filter {it.isFile}.map {it.relativeTo(root).invariantSeparatorsPath}.sorted().toList()
    fun readSource(path:String):String {
        val f=file(path)
        require(f.isFile && f.length()<=2*1024*1024){"请选择 2 MB 以内的文本文件"}
        val bytes=f.readBytes()
        require(bytes.none {it==0.toByte()}){"该文件是二进制文件，请使用对应的文件工具"}
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }
    @Synchronized fun write(name:String, data:String) {
        val dest=file(name)
        if (dest.isFile && dest.readText()==data) return
        invalidateBuild()
        dest.parentFile!!.mkdirs()
        val f=android.util.AtomicFile(dest)
        val s=f.startWrite()
        try { s.write(data.toByteArray()); f.finishWrite(s) } catch(e:Exception){ f.failWrite(s); throw e }
    }
    // Chat routing only needs a yes/no answer, not a sorted workspace index.
    fun requiresGradle() = entries().any { file->
        (file.name.endsWith(".kt") || file.name.endsWith(".java")) &&
            file.isFile && needsGradle(file.relativeTo(root).invariantSeparatorsPath)
    }
    private fun needsGradle(path:String) = path.endsWith(".kt") || path.endsWith(".java") && path!="Preview.java"
    private fun requiresGradle(files:List<String>) = files.any(::needsGradle)
    fun invalidateBuild() {
        if (currentBuild.exists()) check(currentBuild.delete()) { "无法更新构建状态" }
    }

    fun build():File {
        buildWithReceipt()
        return artifact
    }

    internal fun buildWithReceipt():String=checkoutLock.write {
        synchronized(this){buildPreview()}
    }

    private fun buildPreview():String {
        check(WorkspaceStorage.prefs(context).getString("root.$projectId",null)==root.path){"工作区位置已改变，请重新打开"}
        invalidateBuild()
        val files=names()
        check(!requiresGradle(files)) { "工程含 Kotlin 或多文件 Java 源码，请在对话中发起 Gradle 构建。" }
        val raw=File(buildCache,"unsigned.apk")
        val output=File(projectDir,"pending.apk")
        val marker=File(projectDir,"pending-receipt")
        try {
            val native=if("Preview.java" in files)nativeDex(file("Preview.java"),buildCache) else null
            val assets=packPreview(raw,native,files)
            // Rewriting ZIP entries drops their original alignment padding. Android
            // 11+ rejects an unaligned resources.arsc even with a valid signature.
            sign(raw,output,29,align=true)
            val receipt=PreviewIntegrity.verify(output,assets,native!=null)
            marker.writeText(receipt)
            android.system.Os.rename(output.path,artifact.path)
            android.system.Os.rename(marker.path,currentBuild.path)
            return receipt
        } finally {
            marker.delete()
            output.delete()
            raw.delete()
            File(buildCache,"input.jar").delete()
            File(buildCache,"compiled.dex").delete()
        }
    }

    private fun packPreview(raw:File,native:File?,files:List<String>):Map<String,PreviewIntegrity.Asset>{
        val assets=mutableMapOf<String,PreviewIntegrity.Asset>()
        ZipOutputStream(raw.outputStream().buffered()).use { out ->
            ZipInputStream(context.assets.open("runtime.bin")).use { input ->
                while(true) {
                    val entry=input.nextEntry ?: break

                    val copy=ZipEntry(entry.name)
                    if(entry.method==ZipEntry.STORED){copy.method=ZipEntry.STORED;copy.size=entry.size;copy.crc=entry.crc}
                    out.putNextEntry(copy); input.copyTo(out); out.closeEntry()
                }
            }
            if(native!=null) {
                out.putNextEntry(ZipEntry("classes2.dex")); native.inputStream().use {it.copyTo(out)}; out.closeEntry()
            }
            for(name in files){
                if(name.endsWith(".java"))continue
                val entry=ZipEntry("assets/$name")
                out.putNextEntry(entry)
                val input=file(name)
                val length=input.length()
                val copied=input.inputStream().use {it.copyTo(out)}
                out.closeEntry()
                check(copied==length && entry.size==length){"资源在打包期间发生变化，请重新构建"}
                assets[name]=PreviewIntegrity.Asset(length,entry.crc)
            }
        }
        return assets
    }

    fun chatRelease(id:String) = File(artifact.parentFile,"chat-${java.util.UUID.fromString(id)}.apk")

    fun unsignedChatRelease(id:String): File {
        val media = context.externalMediaDirs.firstOrNull { it != null } ?: error("共享存储不可用")
        return File(media,"build-results/${java.util.UUID.fromString(id)}.apk")
    }

    @Synchronized
    fun importGradleApk(uri:android.net.Uri,expectedId:String,digest:String?,destination:File,debug:Boolean=false):String {
        val input = File.createTempFile("gradle-", ".apk", buildCache)
        val output = File.createTempFile("signed-", ".apk", buildCache)
        try {
            context.contentResolver.openInputStream(uri)!!.use { source ->
                input.outputStream().use { source.copyTo(it) }
            }
            if (digest != null) {
                require(apkFileSha256(input) == digest) { "APK 与本次 Gradle 回执的 SHA-256 不符" }
            }
            val pkg = context.packageManager.getPackageArchiveInfo(input.path,0)
                ?: error("无法读取 APK 清单")
            require(pkg.packageName==expectedId) { "安装包 ID 为 "+pkg.packageName+"，与当前项目配置的 "+expectedId+" 不同" }
            val app = requireNotNull(pkg.applicationInfo)
            require((app.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)==debug) { "APK 与所选构建类型不符" }
            require(app.minSdkVersion >= 24) { "该签名流程需要最低 API 24" }
            val signed=if(debug)input else output.also {sign(input,it,app.minSdkVersion)}
            val check = com.android.apksig.ApkVerifier.Builder(signed).setMinCheckedPlatformVersion(app.minSdkVersion).build().verify()
            require(check.isVerified) { "签名校验未通过" }
            android.system.Os.rename(signed.path,destination.path)
            return pkg.packageName+" · "+pkg.versionName
        } finally {
            input.delete()
            output.delete()
        }
    }

    internal fun sign(raw:File,output:File,minSdk:Int,align:Boolean=false) {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias="pocket-project"
        if(!store.containsAlias(alias)){
            KeyPairGenerator.getInstance("RSA","AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(2048).setDigests("SHA-256","SHA-512").setSignaturePaddings("PKCS1","PSS").build())
            }.generateKeyPair()
        }
        val signer=ApkSigner.SignerConfig.Builder(alias,store.getKey(alias,null) as PrivateKey,
            listOf(store.getCertificate(alias) as X509Certificate)).build()

        ApkSigner.Builder(listOf(signer)).setInputApk(raw).setOutputApk(output).setMinSdkVersion(minSdk)
            .setAlignmentPreserved(!align).apply { if(align)setLibraryPageAlignmentBytes(16384) }
            .setV1SigningEnabled(minSdk<24).setV2SigningEnabled(true).setV3SigningEnabled(false).setV4SigningEnabled(false).build().sign()
    }
}



internal fun File.isWorkspaceEntry() = !name.equals(".git",true) && !java.nio.file.Files.isSymbolicLink(toPath())
