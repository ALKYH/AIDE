package com.alky.aide

import android.os.Bundle
import android.util.Xml
import androidx.core.content.edit
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.UUID

internal data class SourceIssue(val path:String,val line:Int,val column:Int,val message:String)
private val issuePattern=Regex("""(?:^|\s)(?:file://)?(.+?\.(?:kt|kts|java|xml)):(?:\s*\((\d+),\s*(\d+)\)|(\d+)(?::(\d+))?)\s*:?\s*(.*)$""")

internal fun sourceIssue(text:String,root:String,exists:(String)->Boolean):SourceIssue? {
    if(text.startsWith("w:") || ": warning:" in text)return null
    val match=issuePattern.find(text.removePrefix("e: ").trim()) ?: return null
    val raw=match.groupValues[1].removePrefix("file://")
    val decoded=runCatching { java.net.URI(raw).path ?: raw }.getOrDefault(raw)
    if(decoded.startsWith("/") && "/checkout/" !in decoded)return null
    val path=if("/checkout/" in decoded) decoded.substringAfter("/checkout/") else
        listOf(root,decoded.removePrefix("./")).filter {it.isNotBlank()}.joinToString("/")
    if(path.startsWith("/") || path.split('/').any {it==".." || it==".git"} || !exists(path))return null
    val line=(match.groupValues[2].ifEmpty {match.groupValues[4]}).toIntOrNull() ?: return null
    val col=(match.groupValues[3].ifEmpty {match.groupValues[5]}).toIntOrNull() ?: 1
    return SourceIssue(path,line.coerceAtLeast(1),col.coerceAtLeast(1),match.groupValues[6].take(400))
}

private fun Workspace.transfer(id:String):File =
    File(context.externalMediaDirs.firstOrNull {it!=null} ?: error("共享存储不可用"),"repo-jobs/"+UUID.fromString(id))
internal fun Workspace.repoLog(id:String)=File(projectDir,"reports/${UUID.fromString(id)}.log")
internal fun Workspace.repoArtifactDirectory():File? {
    val id=preferences.getString("repoArtifactJob",null) ?: return null
    val job=runCatching {UUID.fromString(id)}.getOrNull() ?: return null
    return File(artifact.parentFile,"repo-"+job)
}
internal fun Workspace.repoSignedDirectory():File?=repoArtifactDirectory()?.let {File(it.parentFile,it.name+"-signed")}

internal fun Workspace.repoApks():List<File> {
    val directory=repoArtifactDirectory() ?: return emptyList()
    return directory.walkTopDown().filter {it.isFile && it.extension=="apk"}.sortedBy {it.path}.toList()
}
private fun quoted(value:String)="'"+value.replace("'","'\"'\"'")+"'"

private val repoTaskPattern=Regex(":?[A-Za-z0-9_.-]+(?::[A-Za-z0-9_.-]+)*")
internal fun validRepoTask(task:String)=repoTaskPattern.matches(task.trim()) && !task.trim().startsWith("-")

@Synchronized internal fun Workspace.startRepoJob(test:Boolean,chat:Boolean=false,sandbox:Boolean=false):String {
    check(isRepository){"请新建 Kotlin 工程，或从 GitHub 打开 Gradle 工程"}
    check(preferences.getString("repoState","")!="running"){"已有 Gradle 任务正在运行"}
    val selected=preferences.getString("gradleRoot","").orEmpty()
    require(selected in gradleRoots()){"请选择包含 settings.gradle 的 Gradle 工程目录"}
    val task=if(sandbox)"assembleDebug" else preferences.getString(if(test)"repoTestTask" else "repoBuildTask",if(test)"testDebugUnitTest" else "assembleDebug").orEmpty().trim()
    require(validRepoTask(task)){"请输入单个 Gradle 任务名，可带模块路径"}
    val id=UUID.randomUUID().toString()
    val dir=transfer(id)
    check(dir.mkdirs()){"无法建立任务交接目录"}
    try {
        val archive=File(dir,"source.tar")
        val runnerText=context.assets.open("repo-gradle.sh").bufferedReader().use {it.readText()}
        val hash=java.security.MessageDigest.getInstance("SHA-256")
        val errors=File.createTempFile("tar-",".log",context.cacheDir)
        try {
            val tar=ProcessBuilder("/system/bin/tar","-cf","-","-C",root.path,".").redirectError(errors).start()
            try {
                tar.inputStream.use {source->java.security.DigestOutputStream(archive.outputStream().buffered(),hash).use {source.copyTo(it)}}
                check(tar.waitFor()==0){"无法读取工作区："+errors.readText().takeLast(1200)}
            } finally {tar.destroy()}
        } finally {errors.delete()}
        val sha=hash.digest().joinToString(""){"%02x".format(it)}
        val kind=if(sandbox)"sandbox" else if(test)"test" else "build"
        if(sandbox) {
            for(name in listOf("sandbox.gradle","java/dev/aide/sandbox/DebugGuest.java")){
                val target=File(dir,"kit/$name");target.parentFile!!.mkdirs()
                context.assets.open("sandbox-kit/$name").use {src->target.outputStream().use {src.copyTo(it)}}
            }
        }
        val args=listOf(dir.path,id,selected.ifEmpty {"."},task,kind,sha,sandboxSuffix()).joinToString(" ",transform=::quoted)
        val command="set -- "+args+"\n"+runnerText
        preferences.edit(commit=true){
            putString("repoJob",id);putLong("repoStarted",System.currentTimeMillis());putString("repoKind",kind);putString("repoState","running")
            putString("repoJobRoot",selected);putString("repoJobTask",task);putString("repoJobSummary","已提交 $task")
            if(chat)putString("repoChatJob",id)
            if(test)putString("repoTestResult","测试进行中 · $task")
        }
        dispatchTermux(id,command,false,task)
        return id
    }catch(e:Exception){
        dir.deleteRecursively()
        if(preferences.getString("repoJob","")==id)preferences.edit {
            putString("repoState","failed");putString("repoJobSummary","提交失败："+e.localizedMessage)
            if(test)putString("repoTestResult","测试未启动："+e.localizedMessage)
        }
        throw e
    }
}

private fun junitSummary(files:List<File>):String {
    if(files.isEmpty())return "没有生成 JUnit XML 报告（未执行用例或编译阶段已失败）"
    var total=0;var failed=0;var skipped=0
    val cases=mutableListOf<String>()
    val failures=mutableListOf<String>()
    for(file in files)file.inputStream().buffered().use {stream->
        val parser=Xml.newPullParser()
        parser.setInput(stream,null)
        var name=""
        while(parser.next()!=XmlPullParser.END_DOCUMENT)if(parser.eventType==XmlPullParser.START_TAG){
            fun attr(key:String)=parser.getAttributeValue(null,key).orEmpty()
            when(parser.name){
                "testcase"->{total++;name=attr("classname")+"."+attr("name");if(cases.size<12)cases+=name}
                "failure","error"->{failed++;if(failures.size<12)failures+=name+" · "+attr("message").take(400)}
                "skipped"->skipped++
            }
        }
    }
    return "JUnit · 共 $total 项，通过 ${total-failed-skipped}，失败 $failed，跳过 $skipped\n"+
        (if(failures.isEmpty())cases else failures).joinToString("\n")
}

internal fun Workspace.finishRepoJob(id:String,result:Bundle?) {
    val sandbox=preferences.getString("repoKind","")=="sandbox"
    val test=preferences.getString("repoKind","")=="test"
    val dir=transfer(id)
    var ok=result?.getInt("exitCode",-1)==0 && result.getString("errmsg").isNullOrBlank()
    val task=preferences.getString("repoJobTask","Gradle")
    var summary:String
    var hasApks=false
    try {
        val log=repoLog(id)
        log.parentFile!!.mkdirs()
        val returned=File(dir,"log.txt")
        if(returned.isFile)returned.copyTo(log,overwrite=true)
        else log.writeText(listOf("stdout","stderr","errmsg").mapNotNull {result?.getString(it)}.joinToString("\n"))
        val tail=ArrayDeque<String>()
        log.useLines {lines->lines.forEach {if(tail.size==18)tail.removeFirst();tail.addLast(it.take(600))}}
        val reports=File(dir,"reports").walkTopDown().filter {it.isFile && it.extension=="xml"}.toList()
        val details=if(test)junitSummary(reports) else ""
        if(ok && !test){
            val apks=File(dir,"apks")
            if(sandbox){
                val candidates=apks.walkTopDown().filter {it.isFile && it.extension=="apk" && runCatching {sandboxInfo(it)}.isSuccess}.take(2).toList()
                check(candidates.size==1){"需要一个独立、无设备权限的 Debug 应用 APK"}
                val staged=File(artifact.parentFile,"sandbox-$id.tmp")
                try {candidates.single().copyTo(staged);android.system.Os.rename(staged.path,sandboxApk.path)}finally{staged.delete()}
            }else if(apks.isDirectory){apks.copyRecursively(File(artifact.parentFile,"repo-$id"));hasApks=true}
        }
        summary="$task "+(if(ok)"成功" else "失败")+"\n"+details+
            (if(!ok)"\n"+tail.joinToString("\n").takeLast(3000) else "")
    }catch(e:Exception){ok=false;summary="$task 结果读取失败："+e.localizedMessage}
    finally{dir.deleteRecursively()}
    preferences.edit(commit=true){
        putString("repoState",if(ok)"done" else "failed");putString("repoJobSummary",summary.trim())
        if(test)putString("repoTestResult",summary.trim())
        else if(ok && !sandbox){if(hasApks)putString("repoArtifactJob",id) else remove("repoArtifactJob")}
    }
    TaskAlerts.built(context,ok,if(test)"项目测试" else "仓库任务",preferences.getString("repoChatJob","")==id)
}
