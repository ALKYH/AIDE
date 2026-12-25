package com.alky.aide

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import kotlin.concurrent.write

internal fun privateProjectDir(context:Context,id:String):File =
    if(id=="default")context.filesDir else File(context.filesDir,"projects/"+UUID.fromString(id))

internal object WorkspaceStorage {
    const val external="external"
    const val internal="internal"
    fun prefs(ctx:Context)=ctx.getSharedPreferences("workspace-locations",0)
    fun default(ctx:Context)=prefs(ctx).getString("default",external) ?: external

    fun base(ctx:Context,location:String):File=when(location){
        external-> File(ctx.getExternalFilesDir(null) ?: error("外部存储未挂载"),"workspaces")
        internal-> File(ctx.filesDir,"workspaces")
        else-> File(location).also {require(it.isAbsolute && it.isDirectory){"自选目录不可用，请检查存储设备和文件访问权限"}}
    }
    fun title(location:String)=when(location){external->"外部存储";internal->"私有存储";else->"自选目录"}

    fun selectedFolder(ctx:Context,uri:Uri):File {
        require(uri.authority=="com.android.externalstorage.documents"){"请选择本机或 SD 卡上的文件夹，Git 需要本地文件系统"}
        val doc=DocumentsContract.getTreeDocumentId(uri)
        val volume=doc.substringBefore(':')
        val mount=if(volume.equals("primary",true)) Environment.getExternalStorageDirectory()
            else ctx.getExternalFilesDirs(null).filterNotNull().map {File(it.path.substringBefore("/Android/"))}
                .firstOrNull {it.name.equals(volume,true)} ?: error("无法定位所选存储卷")
        val path=File(mount,doc.substringAfter(':',"")).canonicalFile
        require(path.toPath().startsWith(mount.canonicalFile.toPath()) && path.isDirectory){"目录不可用"}
        return path
    }

    // Each project keeps its own checkout path, independent of the default for new projects.
    @Synchronized fun allocate(ctx:Context,id:String):File {
        val legacy=File(privateProjectDir(ctx,id),"workspace")
        val store=prefs(ctx)
        store.getString("root.$id",null)?.let {return File(it)}
        // Global mode needs private bookkeeping only. Never create an empty
        // checkout in the user's custom project directory for it.
        val device=ctx.getSharedPreferences(projectPrefs(id),0).getString("projectType","")==deviceType
        val mode=if(legacy.isDirectory || device) internal else default(ctx)
        val target=if(legacy.isDirectory)legacy else File(base(ctx,mode),"$id/workspace")
        check(store.edit().putString("root.$id",target.path).putString("mode.$id",mode).commit())
        return target
    }

    @Synchronized fun open(ctx:Context,id:String):File {
        val root=allocate(ctx,id)
        val store=prefs(ctx)
        if(!root.isDirectory){
            check(!store.getBoolean("opened.$id",false) && root.mkdirs()){"工作区无法访问，请恢复原目录或存储权限"}
        }
        check(root.canRead() && root.canWrite()){"工作区不可读写，请恢复存储设备或目录权限"}
        if(!store.getBoolean("opened.$id",false))store.edit().putBoolean("opened.$id",true).apply()
        return root
    }

    fun verifyBase(ctx:Context,location:String):File {
        val dir=base(ctx,location)
        check(dir.isDirectory || dir.mkdirs()){"无法创建工作区目录"}
        val probe=File.createTempFile(".aide-write-",".tmp",dir)
        check(probe.delete()){"无法管理此目录中的文件"}
        return dir
    }

    fun relocate(ws:Workspace,location:String)=ws.checkoutLock.write { synchronized(ws){copyCheckout(ws,location)} }

    private fun copyCheckout(ws:Workspace,location:String) {
        val base=verifyBase(ws.context,location).canonicalFile
        val src=ws.root.canonicalFile
        require(!base.toPath().startsWith(src.toPath())){"请选择当前工作区以外的目录"}
        val project=File(base,ws.projectId)
        val dest=File(project,"workspace")
        if(src==dest){
            prefs(ws.context).edit().putString("mode."+ws.projectId,location).apply()
            return
        }
        check(project.isDirectory || project.mkdirs())
        // A previous copy or user-created folder may already occupy the normal name.
        val target=if(dest.exists())File(project,"workspace-"+UUID.randomUUID()) else dest
        val stage=Files.createTempDirectory(project.toPath(),".aide-copy-")
        try {
            Files.walk(src.toPath()).use {paths->paths.forEach {from->
                if(from!=src.toPath()){
                    val to=stage.resolve(src.toPath().relativize(from))
                    Files.copy(from,to,LinkOption.NOFOLLOW_LINKS)
                    if(Files.isRegularFile(from,LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(from))to.toFile().setExecutable(true)
                }
            }}
            if(location==internal && prefs(ws.context).getString("mode."+ws.projectId,null)!=internal && ws.isRepository){
                // Emulated storage can hide the executable bit even for a tracked Gradle wrapper.
                FileRepositoryBuilder().setGitDir(File(stage.toFile(),".git")).setWorkTree(stage.toFile()).build().use {repo->
                    val index=repo.readDirCache()
                    for(i in 0 until index.entryCount){
                        val entry=index.getEntry(i)
                        if(entry.fileMode==FileMode.EXECUTABLE_FILE){
                            val file=stage.resolve(entry.pathString).normalize()
                            if(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) && file.toRealPath().startsWith(stage.toRealPath()))
                                check(file.toFile().setExecutable(true)){"无法恢复可执行权限 · "+entry.pathString}
                        }
                    }
                }
            }
            Files.move(stage,target.toPath())
            check(prefs(ws.context).edit().putString("mode."+ws.projectId,location)
                .putString("root."+ws.projectId,target.path).commit())
        } finally {
            if(Files.exists(stage))Files.walk(stage).use {paths->paths.sorted(Comparator.reverseOrder()).forEach {Files.deleteIfExists(it)}}
        }
    }
}
