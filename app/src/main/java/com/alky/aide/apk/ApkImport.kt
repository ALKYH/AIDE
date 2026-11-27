package com.alky.aide

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.core.content.edit
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

private const val maxInput=512L*1024*1024
private const val maxResult=192L*1024*1024
internal const val termuxPermission="com.termux.permission.RUN_COMMAND"
internal data class InstalledSource(val name:String,val pkg:String,val system:Boolean)

internal fun installedSources(context:Context):List<InstalledSource> {
    val pm=context.packageManager
    return pm.getInstalledApplications(0).map {info->
        InstalledSource(info.loadLabel(pm).toString(),info.packageName,info.flags and ApplicationInfo.FLAG_SYSTEM!=0)
    }.sortedWith(compareBy({it.system},{it.name.lowercase()},{it.pkg}))
}

private fun copyBounded(input:InputStream,dest:File,limit:Long):Long {
    var bytes=0L
    dest.outputStream().buffered().use {out->
        val buf=ByteArray(64*1024)
        while(true){val n=input.read(buf);if(n<0)break;bytes+=n;require(bytes<=limit){"文件超过大小上限"};out.write(buf,0,n)}
    }
    return bytes
}
private fun ByteArray.hex()=joinToString(""){"%02x".format(it)}
private fun Workspace.analysisDir()=File(projectDir,"analysis")
internal fun Workspace.analysisResult(smali:Boolean=false)=File(analysisDir(),if(smali)"smali.zip" else "result.zip")
internal fun Workspace.analysisLog(smali:Boolean=false)=File(analysisDir(),if(smali)"smali.log" else "analysis.log")
internal fun Workspace.transferDir(id:String)=File(context.externalMediaDirs.firstOrNull {it!=null} ?: error("共享存储不可用"),"apk-analysis/${UUID.fromString(id)}")

internal fun importApk(context:Context,uri:Uri?=null,installed:String?=null):String {
    require((uri==null)!=(installed==null))
    val pm=context.packageManager
    val id=UUID.randomUUID().toString()
    val project=File(context.filesDir,"projects/$id")
    val archive=File(project,"analysis");check(archive.mkdirs())
    try {
        val source=installed?.let {pm.getApplicationInfo(it,0)}
        val parts=source?.let {listOf(it.sourceDir)+it.splitSourceDirs.orEmpty().toList()}.orEmpty()
        val count=if(uri!=null)1 else parts.size
        require(count in 1..64){"APK 分卷数量不受支持"}
        val manifest=StringBuilder()
        var bytes=0L
        var expanded=0L
        var entries=0L
        repeat(count){i->
            val target=File(archive,"part-%03d.apk".format(java.util.Locale.ROOT,i))
            val digest=MessageDigest.getInstance("SHA-256")
            val input=if(uri!=null)requireNotNull(context.contentResolver.openInputStream(uri)) else File(parts[i]).inputStream()
            input.use {bytes+=copyBounded(java.security.DigestInputStream(it,digest),target,maxInput-bytes)}
            ZipFile(target).use {zip->
                require(zip.getEntry("AndroidManifest.xml")!=null){"文件缺少 AndroidManifest.xml"}
                entries+=zip.size();require(entries<=100000){"APK 内文件过多"}
                var dex=0;val abi=sortedSetOf<String>();val seen=HashSet<String>()
                zip.entries().asSequence().forEach {entry->
                    require(entry.name.length in 1..4096 && !entry.name.startsWith('/') && '\\' !in entry.name &&
                        entry.name.split('/').none {it==".."} && entry.name.none {it.isISOControl()} && seen.add(entry.name)){"APK 内含无效或重复的文件路径"}
                    require(entry.size>=0 && entry.size<=512L*1024*1024){"APK 条目过大"}
                    expanded+=entry.size;require(expanded<=1536L*1024*1024){"APK 展开体积过大"}
                    if(Regex("classes[0-9]*[.]dex").matches(entry.name))dex++
                    if(entry.name.startsWith("lib/") && entry.name.endsWith(".so"))abi+=entry.name.substringAfter('/').substringBefore('/')
                }
                val label=if(source==null)"所选 APK" else File(parts[i]).name
                manifest.appendLine("${target.name} · $label · ${zip.size()} 个条目 · $dex 个 DEX")
                if(abi.isNotEmpty())manifest.appendLine("ABI  "+abi.joinToString())
                manifest.appendLine("SHA-256  "+digest.digest().hex()).appendLine()
            }
        }
        val base=File(archive,"part-000.apk")
        val info=pm.getPackageArchiveInfo(base.path,PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("系统无法识别此 APK，请选择完整的基础 APK")
        if(installed!=null)check(info.packageName==installed){"应用在读取期间已更新，请重试"}
        val app=requireNotNull(info.applicationInfo)
        app.sourceDir=base.path;app.publicSourceDir=base.path
        val label=source?.loadLabel(pm)?.toString() ?: runCatching {app.loadLabel(pm).toString()}.getOrDefault(info.packageName)
        val report=buildString {
            appendLine(label);appendLine(info.packageName);appendLine("版本  ${info.versionName.orEmpty()} (${info.longVersionCode})")
            appendLine("最低 API  ${app.minSdkVersion}   目标 API  ${app.targetSdkVersion}")
            appendLine("APK 数量  $count   总大小  ${bytes/1024} KiB")
            info.signingInfo?.apkContentsSigners.orEmpty().forEach {appendLine("签名证书 SHA-256  "+MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex())}
            appendLine();append(manifest);appendLine("声明权限");append(info.requestedPermissions.orEmpty().joinToString("\n").ifEmpty {"无"})
        }
        File(archive,"package.txt").writeText(report)
        context.getSharedPreferences(projectPrefs(id),0).edit(commit=true){putString("projectType","apk");putString("analysisState","new")}
        context.getSharedPreferences("projects",0).edit(commit=true){
            putString("label.$id","$label · APK")
            putString("meta.$id",info.packageName+" · "+if(installed!=null)"已安装应用" else "APK 文件")
        }
        return id
    }catch(e:Exception){
        project.deleteRecursively()
        if(e is java.util.zip.ZipException)throw IllegalArgumentException("所选文件不是有效的 APK 压缩包",e)
        throw e
    }
}

internal fun Workspace.analysisReport()=File(analysisDir(),"package.txt").readText()

internal fun Workspace.archiveEntries():List<String> = analysisDir().listFiles().orEmpty().filter {it.extension=="apk"}.sorted()
    .flatMap {file->ZipFile(file).use {zip->zip.entries().asSequence().filterNot {it.isDirectory}.map {file.name+"/"+it.name}.toList()}}.sorted()

internal fun Workspace.archivePreview(path:String):List<String> {
    val part=path.substringBefore('/')
    require(Regex("part-[0-9]{3}[.]apk").matches(part))
    return ZipFile(File(analysisDir(),part)).use {zip->
        val entry=requireNotNull(zip.getEntry(path.substringAfter('/')))
        val limit=minOf(entry.size,65536L).toInt()
        val bytes=ByteArray(limit)
        java.io.DataInputStream(zip.getInputStream(entry)).use {it.readFully(bytes)}
        val text=if(bytes.any {it==0.toByte()})null else runCatching {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrNull()
        if(text!=null)text.lineSequence().map {it.take(8000)}.toList()+if(entry.size>limit)listOf("… 已显示前 64 KiB") else emptyList()
        else listOf("大小  ${entry.size} 字节","CRC32  ${entry.crc.toString(16).padStart(8,'0')}","文件头（十六进制）","")+
            bytes.take(256).chunked(16).mapIndexed {i,row->"%04x   ".format(i*16)+row.joinToString(" "){"%02x".format(it)}}
    }
}

@Synchronized internal fun Workspace.startAnalysis(smali:Boolean=false){
    check(context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED){"请授权 AIDE 运行 Termux 命令"}
    check(preferences.getString("analysisState","")!="running"){"已有分析任务正在运行"}
    val id=UUID.randomUUID().toString()
    val dir=transferDir(id);check(dir.mkdirs())
    try {
        val kind=if(smali)"smali" else "java"
        preferences.edit(commit=true){putString("analysisJob",id);putString("analysisState","running");putString("analysisKind",kind);putLong("analysisStart",System.currentTimeMillis())}
        val digest=MessageDigest.getInstance("SHA-256")
        ToolDownloads.open(context,if(smali)OptionalTool.APKTOOL else OptionalTool.JADX).use {src->
            java.security.DigestInputStream(src,digest).use {input->File(dir,"kit").outputStream().use {input.copyTo(it)}}
        }
        analysisDir().listFiles().orEmpty().filter {it.extension=="apk"}.forEach {it.copyTo(File(dir,it.name))}
        val runner=context.assets.open("jadx-run.sh").bufferedReader().use {it.readText()}
        val path="'"+dir.path.replace("'","'\"'\"'")+"'"
        dispatchTermux(id,"set -- $path ${digest.digest().hex()} $kind\n"+runner,false,if(smali)"baksmali 反汇编" else "JADX 反编译",callbackHost="apk-analysis")
    }catch(e:Exception){dir.deleteRecursively();preferences.edit {putString("analysisState","failed");putString("analysisMessage",e.message)};throw e}
}

internal fun Workspace.finishAnalysis(id:String,result:Bundle?) {
    val dir=transferDir(id)
    if(preferences.getString("analysisJob","")!=id){dir.deleteRecursively();return}
    val temp=File(analysisDir(),"$id.tmp")
    try{
        val log=File(dir,"jadx.log")
        val detail=if(log.isFile)java.io.RandomAccessFile(log,"r").use {
            val n=minOf(65536L,it.length()).toInt();it.seek(it.length()-n);ByteArray(n).also(it::readFully).toString(Charsets.UTF_8)
        } else ""
        val smali=preferences.getString("analysisKind","java")=="smali"
        analysisLog(smali).writeText(detail.ifBlank {result?.getString("stderr").orEmpty().takeLast(2000)})
        val output=result?.getString("stdout").orEmpty().trim()
        check(result?.getInt("exitCode",-1)==0 && output.lineSequence().lastOrNull() in listOf("JADX_COMPLETE 0","JADX_COMPLETE 1")){
            listOf(result?.getString("errmsg"),result?.getString("stderr"),output).filterNot {it.isNullOrBlank()}.joinToString("\n").takeLast(1300).ifBlank {"未收到 JADX 成功回执"}
        }
        File(dir,"result.zip").inputStream().use {copyBounded(it,temp,maxResult)}
        ZipFile(temp).use {require(it.size() in 1..120000){"输出目录过大"}}
        if(preferences.getString("analysisJob","")==id){
            android.system.Os.rename(temp.path,analysisResult(smali).path)
            val message=if(output.endsWith(" 1"))"部分条目未能解码，可查看分析日志" else if(smali)"Smali 生成完成" else "反编译完成"
            preferences.edit(commit=true){putString("analysisState",if(output.endsWith(" 1"))"partial" else "done")
                putString("analysisMessage",message);putString(if(smali)"smaliResultMessage" else "javaResultMessage",message)}
        }
    }catch(e:Exception){
        if(preferences.getString("analysisJob","")==id)preferences.edit(commit=true){putString("analysisState","failed");putString("analysisMessage",e.localizedMessage)}
    }finally{temp.delete();dir.deleteRecursively()}
}
