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

internal data class OpenProject(val workspace:Workspace,val path:String,val source:String)

// Called on the IO dispatcher. Prefer the stored file and root Gradle scripts before searching a nested checkout.
internal fun openProject(context:Context,id:String):OpenProject {
    val ws=Workspace(context,id)
    ChatTimeline(ws.preferences).interruptOrphans()
    val saved=ws.preferences.getString("lastFile",null)?.takeIf {
        it.isEmpty() || runCatching {ws.file(it).isFile}.getOrDefault(false)
    }
    val path=saved ?: if(ws.isRepository){
        val scripts=listOf("settings.gradle.kts","settings.gradle")
        scripts.firstOrNull {ws.file(it).isFile} ?: ws.entries()
            .firstOrNull {it.name in scripts && it.isFile}?.relativeTo(ws.root)?.invariantSeparatorsPath ?: "README.md"
    }else "index.html"
    return OpenProject(ws,path,if(path.isEmpty())"" else runCatching {ws.readSource(path)}.getOrDefault(""))
}

class Workspace(val context: Context, val projectId:String = "default") {
    internal val projectDir = privateProjectDir(context,projectId).apply { mkdirs() }
    val preferences = context.getSharedPreferences(projectPrefs(projectId), Context.MODE_PRIVATE)
    internal val checkoutLock=java.util.concurrent.locks.ReentrantReadWriteLock()
    private val buildCache = File(context.cacheDir,"builds/$projectId").apply { mkdirs() }
    val root = WorkspaceStorage.open(context,projectId)
    val artifact = File(File(context.filesDir,if(projectId=="default") "releases" else "releases/$projectId").apply { mkdirs() }, "作品.apk")
    private val currentBuild = File(projectDir,"current-build")
    val readyToInstall get() = artifact.isFile && currentBuild.isFile
    val hasPreviousBuild get() = artifact.isFile || (projectId=="default" && File(context.filesDir,"作品.apk").isFile)
    val isRepository get() = File(root,".git").isDirectory
    init {
        val web = !isRepository && preferences.getString("projectType","")!="apk"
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
        require(f.isFile && f.length()<=2*1024*1024){"请选择 2 MB 以内的源码文件"}
        val bytes=f.readBytes()
        require(bytes.none {it==0.toByte()}){"二进制文件保留在工程中，请选择源码文件"}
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
    fun requiresGradle() = names().any { it.endsWith(".kt") || it.endsWith(".java") && it != "Preview.java" }
    fun invalidateBuild() {
        if (currentBuild.exists()) check(currentBuild.delete()) { "无法更新构建状态" }
    }

    @Synchronized fun build(): File {
        check(!requiresGradle()) { "工程含 Kotlin 或多文件 Java 源码，请在产出页选择 Gradle 构建。" }
        val native = file("Preview.java").takeIf { it.exists() }?.let { nativeDex(it,buildCache) }
        val raw=File(buildCache,"unsigned.apk")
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
            for (name in names().filterNot { it.endsWith(".java") }) {
                out.putNextEntry(ZipEntry("assets/"+name)); file(name).inputStream().use {it.copyTo(out)}; out.closeEntry()
            }
        }
        val output=File(projectDir,"pending.apk")
        // Rewriting ZIP entries drops their original alignment padding. Android
        // 11+ rejects an unaligned resources.arsc even with a valid signature.
        sign(raw,output,29,align=true)
        android.system.Os.rename(output.path,artifact.path)
        currentBuild.createNewFile()
        return artifact
    }
    val gradleRelease get() = File(artifact.parentFile,"release.apk")
    fun chatRelease(id:String) = File(artifact.parentFile,"chat-${java.util.UUID.fromString(id)}.apk")

    fun unsignedChatRelease(id:String): File {
        val media = context.externalMediaDirs.firstOrNull { it != null } ?: error("共享存储不可用")
        return File(media,"build-results/${java.util.UUID.fromString(id)}.apk")
    }

    @Synchronized
    fun importGradleApk(uri:android.net.Uri,expectedId:String,digest:String?=null,destination:File=gradleRelease,debug:Boolean=false):String {
        val input = File.createTempFile("gradle-", ".apk", buildCache)
        val output = File.createTempFile("signed-", ".apk", buildCache)
        try {
            context.contentResolver.openInputStream(uri)!!.use { source ->
                input.outputStream().use { source.copyTo(it) }
            }
            if (digest != null) {
                val sha = java.security.MessageDigest.getInstance("SHA-256")
                input.inputStream().use { stream ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        sha.update(buffer,0,count)
                    }
                }
                require(sha.digest().joinToString("") { "%02x".format(it) } == digest) { "APK 与本次 Gradle 回执的 SHA-256 不符" }
            }
            val pkg = context.packageManager.getPackageArchiveInfo(input.path,0)
                ?: error("无法读取 APK 清单")
            require(pkg.packageName==expectedId) { "安装包 ID 为 "+pkg.packageName+"，与产出页的 "+expectedId+" 不同" }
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
