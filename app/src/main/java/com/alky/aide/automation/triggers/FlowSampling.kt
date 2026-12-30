package com.alky.aide

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlin.concurrent.read

internal fun eventDigest(value:String):String=
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).toHexString()

private fun projectRoot(context:Context,project:String):File {
    val type=context.getSharedPreferences(projectPrefs(project),0).getString("projectType","")
    require(type!=deviceType && type!="apk"){"请选择普通项目"}
    val root=File(checkNotNull(WorkspaceStorage.prefs(context).getString("root.$project",null))).canonicalFile
    check(root.isDirectory){"项目目录不可用"}
    return root
}

private fun stat(file:File):BasicFileAttributes?=try{
    Files.readAttributes(file.toPath(),BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
}catch(_:NoSuchFileException){null}

private fun BasicFileAttributes.stamp()=listOf(fileKey(),size(),lastModifiedTime()).joinToString("|")

// A missing target is a legitimate state. Permission loss and unmounted storage
// must never be mistaken for deletion or produce a new baseline.
internal fun sampleWorkspace(root:File,relative:String,directory:Boolean):String {
    require(validWatch(relative))
    var target=root
    for(part in relative.split('/')){
        target=File(target,part)
        require(!Files.isSymbolicLink(target.toPath())){"不能通过符号链接监控文件"}
    }
    require(target==target.canonicalFile){"不能通过别名监控文件"}
    val info=stat(target) ?: return ""
    if(!directory){
        require(info.isRegularFile){"请选择普通文件"}
        return info.stamp()
    }
    require(info.isDirectory){"请选择文件夹"}
    // Only immediate, regular children; sorted opaque identifiers, no paths in the alarm store.
    val rows=sortedMapOf<String,String>()
    Files.newDirectoryStream(target.toPath()).use {stream->
        var count=0
        for(entry in stream){
            check(++count<=1024){"目录超过 1024 项，请改为监控子目录"}
            if(entry.fileName.toString().equals(".git",true))continue
            val child=stat(entry.toFile()) ?: continue
            if(child.isRegularFile)rows[eventDigest(entry.fileName.toString())]=eventDigest(child.stamp())
        }
    }
    return rows.entries.joinToString(",",prefix="dir:"){it.key+"="+it.value}
}

private fun sampleGit(context:Context,project:String,root:File,event:String):String {
    val checkout=File(root,".git")
    val directory=if(checkout.isDirectory)checkout else File(privateProjectDir(context,project),"history.git")
    require(!Files.isSymbolicLink(directory.toPath()) && directory.isDirectory && File(directory,"HEAD").isFile){
        "请先在工作区打开 Git 仓库"
    }
    // Opening a repository for sampling must not initialize, fetch, or run hooks.
    val repo=FileRepositoryBuilder().setGitDir(directory).setWorkTree(root).setMustExist(true).build()
    return Git(repo).use { git->
        when(event){
            "branch" -> repo.fullBranch?.takeIf {it.startsWith("refs/heads/")} ?: "DETACHED"
            "commit" -> repo.resolve("HEAD")?.name ?: "unborn"
            else -> {
                val status=git.status().call()
                val paths=listOf(status.added,status.changed,status.removed,status.conflicting,status.modified,
                    status.missing,status.untracked)
                val digest=MessageDigest.getInstance("SHA-256")
                val index=repo.readDirCache()
                for((group,files) in paths.withIndex()){
                    for(path in files.sorted()){
                        val file=File(root,path)
                        val metadata=if(file.canonicalFile==file && file.path.startsWith(root.path+"/"))stat(file)?.stamp() else null
                        val staged=index.getEntry(path)?.objectId?.name
                        digest.update("$group|$path|$staged|$metadata\u0000".toByteArray())
                    }
                }
                digest.digest().toHexString()
            }
        }
    }
}

internal fun FlowSchedule.sample(context:Context,project:String):String {
    require(sampled)
    return when(kind){
        // Relocation, editor saves and Python transactions use this same lock.
        // A scan must not turn a mid-commit view into a false deletion event.
        "file","directory" -> Workspaces.lock(project).read {
            sampleWorkspace(projectRoot(context,project),watch,kind=="directory")
        }
        "git" -> Workspaces.lock(project).read {
            sampleGit(context,project,projectRoot(context,project),event)
        }
        else -> when(event){
            "charge","unplug" -> context.getSystemService(BatteryManager::class.java).isCharging.toString()
            "network","wifi" -> {
                val manager=context.getSystemService(ConnectivityManager::class.java)
                val current=manager.activeNetwork ?: return "offline"
                val caps=manager.getNetworkCapabilities(current) ?: error("网络正在切换")
                if(event=="wifi")caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI).toString()
                else listOf(NetworkCapabilities.TRANSPORT_WIFI,NetworkCapabilities.TRANSPORT_CELLULAR,
                    NetworkCapabilities.TRANSPORT_ETHERNET,NetworkCapabilities.TRANSPORT_VPN,
                    NetworkCapabilities.TRANSPORT_BLUETOOTH).filter {caps.hasTransport(it)}.joinToString(",")
            }
            else -> error("未知设备事件")
        }
    }
}

private fun watchEntries(value:String,directory:Boolean):Map<String,String> = when {
    value.isEmpty() -> emptyMap()
    !directory -> mapOf("file" to value)
    else -> value.removePrefix("dir:").split(',').filter {it.isNotEmpty()}
        .associate {it.substringBefore("=") to it.substringAfter("=")}
}

internal fun FlowSchedule.matchesChange(before:String,after:String):Boolean {
    if(before==after)return false
    if(kind=="device")return when(event){
        "charge","wifi" -> after=="true"
        "unplug" -> after=="false"
        else -> true
    }
    if(kind=="git")return true
    val old=watchEntries(before,kind=="directory")
    val next=watchEntries(after,kind=="directory")
    return when(fileEvent){
        "created" -> next.keys.any {it !in old}
        "deleted" -> old.keys.any {it !in next}
        "modified" -> next.any {(key,value)->key in old && old[key]!=value}
        "any" -> old!=next
        else -> next.any {(key,value)->old[key]!=value}
    }
}
