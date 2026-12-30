package com.alky.aide

import android.content.Context
import androidx.core.content.edit
import com.android.apksig.ApkVerifier
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.net.ssl.HttpsURLConnection

internal enum class OptionalTool(val title:String,val purpose:String,val base:String,val suffix:String) {
    TERMUX("完整 Termux 安装包","编译与包管理 · F-Droid","0.118.3","apk"),
    JADX("JADX","APK 源码和资源分析","1.5.6","zip"),
    APKTOOL("Apktool","资源解码、Smali 和回编译","3.0.3","jar")
}

private const val maven="https://repo.maven.apache.org/maven2/org/apktool/apktool-cli"
private const val fdroid="https://f-droid.org"
private const val termuxSigner="228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42"
private const val maxDownload=220L*1024*1024
private val releaseVersion=Regex("[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,4}")
private val hexDigest=Regex("[a-f0-9]{64}")

internal fun compareToolVersions(left:String,right:String):Int {
    require(releaseVersion.matches(left) && releaseVersion.matches(right))
    return left.split('.').map(String::toInt).zip(right.split('.').map(String::toInt))
        .firstNotNullOfOrNull {(a,b)->a.compareTo(b).takeIf {it!=0}} ?: 0
}
private data class Release(val version:String,val hash:String="",val size:Long=0,val code:Long=0){
    fun json()=JSONObject().put("version",version).put("hash",hash).put("size",size).put("code",code).toString()
    companion object {
        fun parse(value:String)=JSONObject(value).let {Release(it.getString("version"),it.getString("hash"),it.getLong("size"),it.getLong("code"))}
    }
}
private fun OptionalTool.baseline()=when(this){
    OptionalTool.TERMUX->Release(base,"e6265a57eb5ca363808488e3b01955958bed93bc0c8a0d281849b363b11027ec",113880067,1002)
    OptionalTool.APKTOOL->Release(base,"29fc610eed9dd349e75d40fd5af02538e0118b08d56a61ef6f53f8256adadc9a",22688085)
    OptionalTool.JADX->Release(base,size=15588567)
}
private fun ByteArray.asHex()=joinToString(""){"%02x".format(it)}
private fun File.digest():String {
    val md=MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use {input->val buf=ByteArray(65536);while(true){val n=input.read(buf);if(n<0)break;md.update(buf,0,n)}}
    return md.digest().asHex()
}

internal data class ToolActivity(val label:String,val received:Long=0,val total:Long=0,val busy:Boolean=false)
internal data class ToolLocal(val version:String,val bytes:Long)
internal object ToolDownloads {
    private val locks=OptionalTool.entries.associateWith {Any()}
    private val queued=java.util.concurrent.ConcurrentHashMap.newKeySet<OptionalTool>()
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    val activity=MutableStateFlow<Map<OptionalTool,ToolActivity>>(emptyMap())
    private fun notify(tool:OptionalTool,label:String,received:Long=0,total:Long=0,busy:Boolean=false){
        activity.update {it+(tool to ToolActivity(label,received,total,busy))}
    }
    fun prefs(context:Context)=context.getSharedPreferences("optional-tools",Context.MODE_PRIVATE)
    private fun dir(context:Context,tool:OptionalTool)=File(context.filesDir,"optional-tools/"+tool.name.lowercase())
    private fun offer(context:Context,tool:OptionalTool)=prefs(context).getString("offer."+tool.name,null)?.let(Release::parse)
        ?.takeIf {compareToolVersions(it.version,tool.base)>=0} ?: tool.baseline()
    fun available(context:Context,tool:OptionalTool)=offer(context,tool).version
    fun downloadSize(context:Context,tool:OptionalTool)=offer(context,tool).size
    private fun active(context:Context,tool:OptionalTool):Pair<Release,File>? {
        val release=prefs(context).getString("active."+tool.name,null)?.let(Release::parse) ?: return null
        if(!hexDigest.matches(release.hash))return null
        val file=File(dir(context,tool),release.hash+"."+tool.suffix)
        return if(file.isFile)release to file else null
    }
    fun local(context:Context,tool:OptionalTool)=active(context,tool)?.let {(r,f)->ToolLocal(r.version,f.length())}

    private fun <T> request(url:String,head:Boolean=false,read:(InputStream,Long)->T):T {
        var target=URL(url)
        repeat(8){
            require(target.protocol=="https")
            val c=target.openConnection() as HttpsURLConnection
            try {
                if(head)c.requestMethod="HEAD"
                c.instanceFollowRedirects=false;c.connectTimeout=18000;c.readTimeout=45000
                c.setRequestProperty("User-Agent","AIDE-Android/1.0");c.setRequestProperty("Accept-Encoding","identity")
                val code=c.responseCode
                if(code in listOf(301,302,303,307,308))target=URL(target,requireNotNull(c.getHeaderField("Location")))
                else {
                    if(code!=200)throw java.io.IOException("${target.host} 返回 HTTP $code")
                    return c.inputStream.buffered().use {read(it,c.contentLengthLong)}
                }
            }finally {c.disconnect()}
        }
        error("下载地址重定向次数过多")
    }
    internal fun latestAide()=JSONObject(metadata("https://api.github.com/repos/ALKYH/AIDE/releases/latest"))
    internal fun latestAideChecksums()=metadata("$aideRepo/releases/latest/download/SHA256SUMS.txt")
    internal fun aideSize(release:AppRelease)=request(release.url,head=true){_,size->
        require(size in 1..maxDownload)
        size
    }
    private fun metadata(url:String)=request(url){input,_->
        val out=java.io.ByteArrayOutputStream()
        val buf=ByteArray(8192)
        while(true){val n=input.read(buf);if(n<0)break;check(out.size()+n<=2_097_152);out.write(buf,0,n)}
        out.toString("UTF-8")
    }
    private fun latest(tool:OptionalTool):Release {
        val base=tool.baseline()
        return when(tool){
            OptionalTool.TERMUX->{
                val info=JSONObject(metadata("$fdroid/api/v1/packages/com.termux"))
                val code=info.getLong("suggestedVersionCode")
                if(code<=base.code)return base
                val releases=info.getJSONArray("packages")
                val entry=(0 until releases.length()).map(releases::getJSONObject).first {it.getLong("versionCode")==code}
                Release(entry.getString("versionName"),code=code)
            }
            OptionalTool.JADX->{
                val info=JSONObject(metadata("https://api.github.com/repos/skylot/jadx/releases/latest"))
                val v=info.getString("tag_name").removePrefix("v")
                check(releaseVersion.matches(v) && v.startsWith("1.")){"上游 $v 需要更新 AIDE 以确认兼容性"}
                if(compareToolVersions(v,base.version)<=0)return base
                val assets=info.getJSONArray("assets")
                val asset=(0 until assets.length()).map(assets::getJSONObject).first {it.getString("name")=="jadx-$v.zip"}
                Release(v,asset.getString("digest").removePrefix("sha256:"),asset.getLong("size"))
            }
            OptionalTool.APKTOOL->{
                val versions=Regex("<version>([0-9]+[.][0-9]+[.][0-9]+)</version>").findAll(metadata("$maven/maven-metadata.xml"))
                    .map {it.groupValues[1]}.filter {releaseVersion.matches(it) && it.startsWith("3.")}
                val v=versions.maxWithOrNull(::compareToolVersions) ?: error("未找到兼容版本")
                if(compareToolVersions(v,base.version)<=0)return base
                val variants=JSONObject(metadata("$maven/$v/apktool-cli-$v.module")).getJSONArray("variants")
                val artifact=(0 until variants.length()).flatMap {i->
                    val files=variants.getJSONObject(i).optJSONArray("files") ?: JSONArray()
                    (0 until files.length()).map(files::getJSONObject)
                }.first {it.getString("name")=="apktool-cli-$v.jar"}
                Release(v,artifact.getString("sha256"),artifact.getLong("size"))
            }
        }.also {r->
            require(releaseVersion.matches(r.version))
            if(tool!=OptionalTool.TERMUX && r!=base)require(hexDigest.matches(r.hash) && r.size in 1..maxDownload)
        }
    }
    fun check(context:Context,tool:OptionalTool)=launch(context,tool){
        notify(tool,"正在检查上游版本",busy=true)
        val next=latest(tool)
        prefs(it).edit(commit=true){putString("offer."+tool.name,next.json())}
        notify(tool,if(compareToolVersions(next.version,local(it,tool)?.version ?: tool.base)>0)"可更新至 "+next.version else "已检查 · "+next.version)
    }
    private fun launch(context:Context,tool:OptionalTool,work:(Context)->Unit){
        val app=context.applicationContext
        if(!queued.add(tool))return
        scope.launch {synchronized(locks.getValue(tool)){
            try{work(app)}catch(e:Exception){notify(tool,e.localizedMessage ?: "操作失败")}
            finally{queued.remove(tool)}
        }}
    }
    fun fetch(context:Context,tool:OptionalTool)=launch(context,tool){prepare(it,tool,force=true)}
    fun storedBytes(context:Context,tool:OptionalTool):Long =
        dir(context,tool).listFiles().orEmpty().filter {it.isFile}.sumOf {it.length()}+
            if(tool==OptionalTool.TERMUX)legacyInstaller(context).length() else 0L

    fun clearStored(context:Context,tool:OptionalTool)=synchronized(locks.getValue(tool)){
        val folder=dir(context,tool)
        check(!folder.exists() || folder.deleteRecursively()){"清理组件缓存失败"}
        if(tool==OptionalTool.TERMUX){
            val legacy=legacyInstaller(context)
            check(!legacy.exists() || legacy.delete()){"清理旧安装包失败"}
        }
        prefs(context).edit(commit=true){remove("active."+tool.name)}
        notify(tool,"已清理 AIDE 中的下载文件")
    }
    fun clear(context:Context,tool:OptionalTool)=launch(context,tool){clearStored(it,tool)}
    private fun legacyInstaller(context:Context)=File(context.cacheDir,"installers/Termux-0.118.3.apk")

    internal fun download(url:String,hash:String,expected:Long,out:OutputStream,progress:(Long,Long)->Unit){
        request(url){input,reported->
            require(reported<=maxDownload && (expected==0L || reported<0 || reported==expected)){"服务器返回的文件大小与清单不同"}
            val md=MessageDigest.getInstance("SHA-256")
            val buf=ByteArray(65536);var total=0L;var last=0L
            while(true){val n=input.read(buf);if(n<0)break;total+=n
                check(total<=maxDownload && (expected==0L || total<=expected)){"下载文件超出预期大小"}
                md.update(buf,0,n);out.write(buf,0,n)
                if(total-last>=262144){progress(total,if(expected>0)expected else reported);last=total}
            }
            require(total>0 && (expected==0L || total==expected)){"下载未完成"}
            if(hash.isNotEmpty())require(md.digest().asHex()==hash){"下载文件 SHA-256 校验失败"}
            progress(total,if(expected>0)expected else total)
        }
    }
    private fun buildSlimJadx(context:Context,stage:File){
        val parts=JSONArray(context.assets.open("jadx-classpath.json").bufferedReader().use {it.readText()})
        val total=(0 until parts.length()).sumOf {parts.getJSONObject(it).getLong("size")}
        var done=0L
        ZipOutputStream(stage.outputStream().buffered()).use {zip->
            for(i in 0 until parts.length()){
                val part=parts.getJSONObject(i);val name=part.getString("name");val size=part.getLong("size")
                zip.putNextEntry(ZipEntry("lib/$name").apply {time=0L})
                download(part.getString("url"),part.getString("sha256"),size,zip){n,_->notify(OptionalTool.JADX,"下载 $name",done+n,total,true)}
                zip.closeEntry();done+=size
            }
        }
    }
    private fun validate(context:Context,tool:OptionalTool,r:Release,file:File){
        when(tool){
            OptionalTool.TERMUX->{
                val info=context.packageManager.getPackageArchiveInfo(file.path,0) ?: error("Termux 安装包无效")
                require(info.packageName=="com.termux" && info.longVersionCode==r.code){"安装包身份或版本不符"}
                val signature=ApkVerifier.Builder(file).build().verify()
                require(signature.isVerified && signature.signerCertificates.singleOrNull()?.let {
                    MessageDigest.getInstance("SHA-256").digest(it.encoded).asHex()
                }==termuxSigner){"F-Droid 签名校验失败"}
            }
            OptionalTool.APKTOOL->ZipFile(file).use {z->require(z.getEntry("brut/apktool/Main.class")!=null && z.getEntry("com/android/tools/smali/baksmali/Main.class")!=null){"Apktool 入口不兼容"}}
            OptionalTool.JADX->ZipFile(file).use {z->require(z.entries().asSequence().any {it.name.startsWith("lib/jadx-") && it.name.endsWith(".jar")}){"JADX 发行包格式不兼容"}}
        }
    }

    private fun prepare(context:Context,tool:OptionalTool,force:Boolean):File {
        val current=active(context,tool)
        if(!force && current!=null && current.second.digest()==current.first.hash)return current.second
        val candidate=offer(context,tool)
        val r=if(current!=null && compareToolVersions(current.first.version,candidate.version)>0)current.first else candidate
        val folder=dir(context,tool);folder.mkdirs()
        folder.listFiles()?.filter {it.name.startsWith("partial-")}?.forEach {it.delete()}
        val stage=File.createTempFile("partial-","."+tool.suffix,folder)
        notify(tool,"准备下载 "+r.version,total=r.size,busy=true)
        try {
            val legacy=legacyInstaller(context)
            if(tool==OptionalTool.TERMUX && current==null && r==tool.baseline() && legacy.isFile && legacy.digest()==r.hash)
                legacy.copyTo(stage,overwrite=true)
            else if(tool==OptionalTool.JADX && r.version==tool.base)buildSlimJadx(context,stage)
            else {
                val url=when(tool){
                    OptionalTool.TERMUX->"$fdroid/repo/com.termux_${r.code}.apk"
                    OptionalTool.APKTOOL->"$maven/${r.version}/apktool-cli-${r.version}.jar"
                    OptionalTool.JADX->"https://github.com/skylot/jadx/releases/download/v${r.version}/jadx-${r.version}.zip"
                }
                fun transfer(address:String,label:String){
                    stage.outputStream().buffered().use {out->download(address,r.hash,r.size,out){bytes,total->notify(tool,label,bytes,total,true)}}
                }
                if(tool==OptionalTool.TERMUX)try{
                    transfer("https://mirrors.tuna.tsinghua.edu.cn/fdroid/repo/com.termux_${r.code}.apk","清华 F-Droid 镜像 · "+r.version)
                }catch(_:java.io.IOException){transfer(url,"F-Droid 主站 · "+r.version)}
                else transfer(url,"下载 "+r.version)
            }
            notify(tool,"正在校验 "+r.version,busy=true)
            validate(context,tool,r,stage)
            val hash=stage.digest()
            val file=File(folder,"$hash."+tool.suffix)
            android.system.Os.rename(stage.path,file.path)
            check(prefs(context).edit().putString("active."+tool.name,r.copy(hash=hash,size=file.length()).json()).commit())
            folder.listFiles()?.filter {it!=file && it.extension==tool.suffix}?.forEach {it.delete()}
            if(tool==OptionalTool.TERMUX)legacy.delete()
            notify(tool,"已就绪 · "+r.version)
            return file
        }catch(e:Exception){notify(tool,e.localizedMessage ?: "下载失败");throw e}
        finally{stage.delete()}
    }
    fun open(context:Context,tool:OptionalTool):InputStream=synchronized(locks.getValue(tool)){prepare(context,tool,false).inputStream()}
    fun installer(context:Context):android.net.Uri=synchronized(locks.getValue(OptionalTool.TERMUX)){
        val file=prepare(context,OptionalTool.TERMUX,false)
        androidx.core.content.FileProvider.getUriForFile(context,context.packageName+".releases",file)
    }
}
