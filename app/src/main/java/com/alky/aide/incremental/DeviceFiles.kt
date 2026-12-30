package com.alky.aide

import com.alky.aide.engine.WorkEntry

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

internal data class DeviceEntry(
    val path:String,val name:String,val directory:Boolean,
    val size:Long=0,val modified:Long=0,val writable:Boolean=false,
    val detail:String="",val available:Boolean=true,val deletable:Boolean=writable
)

internal const val deviceFileLimit=8*1024*1024
internal fun InputStream.deviceBytes():ByteArray=use {stream->
    val result=ByteArrayOutputStream()
    val buffer=ByteArray(32*1024)
    while(true){
        val count=stream.read(buffer)
        if(count<0)break
        check(count>0){"未能读取文件"}
        check(count<=deviceFileLimit-result.size()){"仅支持 8 MiB 以内的文件"}
        result.write(buffer,0,count)
    }
    result.toByteArray()
}

internal fun deviceName(name:String)=name.isNotBlank() && name.length<=255 &&
    name!="." && name!=".." && !name.equals(".git",true) &&
    name.none {it=='/' || it=='\\' || it.isISOControl()} && name.toByteArray().size<=255

/** Virtual roots are capabilities, not prefixes that can be joined to arbitrary
 * paths. No device path is passed to Workspace and SAF IDs remain opaque. */
internal class DeviceFiles(val ws:Workspace):DocumentSource{
    private val context=ws.context.applicationContext
    private val resolver=context.contentResolver
    private val grants=context.getSharedPreferences("device-trees",Context.MODE_PRIVATE)
    private val prefix=ws.projectId+"."
    private val manager get()=checkNotNull(context.getSystemService(StorageManager::class.java))
    private val readFlag=Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val writeFlag=Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    companion object {
        // Serialize compare-and-publish even when two projects or an undo and
        // an editor address the same document under different virtual names.
        private val publishing=Any()
        private val volumeId=Regex("""[a-zA-Z0-9-]{1,64}""")
        private val order=compareByDescending<DeviceEntry> {it.directory}
            .thenBy(String.CASE_INSENSITIVE_ORDER){it.name}.thenBy {it.name}
    }

    private fun volumes()=manager.storageVolumes.mapNotNull {v->
        val key=if(v.isPrimary)"primary" else "volume-"+(v.uuid?.takeIf(volumeId::matches) ?: return@mapNotNull null)
        key to v
    }.toMap()

    private fun mounted(volume:StorageVolume)=volume.state in setOf(Environment.MEDIA_MOUNTED,Environment.MEDIA_MOUNTED_READ_ONLY)
    private fun direct()=if(Build.VERSION.SDK_INT>=30)Environment.isExternalStorageManager()
        else Environment.isExternalStorageLegacy() && context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun volumeRoot(volume:StorageVolume):File {
        check(mounted(volume)){"存储卷未挂载，请重新连接"}
        check(direct()){"请通过系统文件选择器授权此目录，或在设置中授予所有文件访问权限"}
        if(Build.VERSION.SDK_INT>=30)return checkNotNull(volume.directory){"无法定位存储卷"}
        return if(volume.isPrimary)Environment.getExternalStorageDirectory() else File("/storage",checkNotNull(volume.uuid))
    }

    fun valid(path:String):Boolean {
        if(path.length !in 1..4096)return false
        val parts=path.split('/')
        if(parts.size>128 || !parts.all(::deviceName))return false
        val key=parts.first()
        return when {
            key=="home"->true
            key.startsWith("tree-")->grants.contains(prefix+key)
            key=="primary" || key.startsWith("volume-") && key in volumes()->
                !(parts.getOrNull(1).equals("Android",true) && (parts.getOrNull(2).equals("data",true) ||
                    parts.getOrNull(2).equals("obb",true)))
            else->false
        }
    }

    private fun nativeRoot(key:String):File{
        if(key!="home")return volumeRoot(checkNotNull(volumes()[key]){"存储卷不可用，请重新连接"})
        // The platform may expose the same sandbox as /data/user/0/<package>
        // and /data/data/<package>. Normalize only the platform-owned base.
        // Reject symlinks in the remaining project-specific path as usual.
        val target=ws.root.absoluteFile.toPath()
        for(base in listOf(context.filesDir,context.cacheDir)){
            val prefix=base.absoluteFile.toPath()
            if(target.startsWith(prefix))return base.canonicalFile.toPath().resolve(prefix.relativize(target)).toFile()
        }
        return ws.root
    }

    /** For external viewers only. Mutations always go through replace, which
     * holds the actual parent directory descriptor throughout publication. */
    fun local(path:String):File?{
        require(valid(path)){"无效的文件位置"}
        if(path.startsWith("tree-"))return null
        val parent=nativeRoot(path.substringBefore('/')).absoluteFile
        require(parent==parent.canonicalFile){"文件位置已改变，请重新选择目录"}
        val file=File(parent,path.substringAfter('/',""))
        require(file.canonicalFile==file && file.toPath().startsWith(parent.toPath())){"不支持符号链接"}
        try {
            val stat=android.system.Os.lstat(file.path)
            require(android.system.OsConstants.S_ISDIR(stat.st_mode) ||
                android.system.OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink==1L){"请选择普通文件或目录"}
        }catch(e:android.system.ErrnoException){
            if(e.errno!=android.system.OsConstants.ENOENT)throw e
        }
        return file
    }

    fun grant(uri:Uri,flags:Int):String=synchronized(publishing){
        require(uri.scheme=="content" && DocumentsContract.isTreeUri(uri) && flags and readFlag!=0){"请选择可读取的文件夹"}
        val tree=DocumentsContract.buildTreeDocumentUri(requireNotNull(uri.authority),DocumentsContract.getTreeDocumentId(uri))
        val root="tree-"+UUID.nameUUIDFromBytes(tree.toString().toByteArray())
        val previous=resolver.persistedUriPermissions.firstOrNull {it.uri==tree}
        val requested=flags and (readFlag or writeFlag)
        resolver.takePersistableUriPermission(tree,requested)
        try {
            val title=DeviceFilesTree(resolver,tree,root,requested and writeFlag!=0).rootEntry()
            check(title.directory){"选择的位置不是目录"}
            check(grants.edit().putString(prefix+root,tree.toString()).putString("title.$prefix"+root,title.name)
                .putBoolean("write.$prefix"+root,requested and writeFlag!=0).commit()){"无法保存目录授权"}
        }catch(e:Exception){
            if(previous==null)runCatching {resolver.releasePersistableUriPermission(tree,requested)}
            throw e
        }
        root
    }

    fun forget(root:String)=synchronized(publishing){
        require(root.startsWith("tree-") && !root.contains('/')){"只能移除已授权的目录"}
        val raw=grants.getString(prefix+root,null) ?: return@synchronized
        check(grants.edit().remove(prefix+root).remove("title.$prefix"+root).remove("write.$prefix"+root).commit())
        if(raw !in grants.all.values){
            val uri=Uri.parse(raw)
            val persisted=resolver.persistedUriPermissions.firstOrNull {it.uri==uri} ?: return@synchronized
            val modes=(if(persisted.isReadPermission)readFlag else 0) or (if(persisted.isWritePermission)writeFlag else 0)
            if(modes!=0)resolver.releasePersistableUriPermission(uri,modes)
        }
    }

    private fun roots()=buildList {
        val direct=direct()
        for((key,v) in volumes()){
            val online=mounted(v)
            val enabled=online && direct
            add(DeviceEntry(key,if(v.isPrimary)"内部存储" else v.getDescription(context),true,writable=enabled && v.state==Environment.MEDIA_MOUNTED,
                detail=when { !online->"存储卷未挂载"; !direct->"需要授权"; v.isRemovable->"可移除存储";else->"本机共享文件" },
                available=enabled,deletable=false))
        }
        val persisted=resolver.persistedUriPermissions.associateBy {it.uri.toString()}
        for((key,uri) in grants.all.toSortedMap()){
            if(!key.startsWith(prefix+"tree-") || uri !is String)continue
            val permission=persisted[uri]
            val readable=permission?.isReadPermission==true
            add(DeviceEntry(key.removePrefix(prefix),grants.getString("title.$key",null) ?: "授权目录",true,
                writable=permission?.isWritePermission==true && grants.getBoolean("write.$key",false),
                detail=if(readable)"系统授权目录" else "授权已失效",available=readable,deletable=false))
        }
    }

    private fun tree(path:String):DeviceFilesTree?{
        require(valid(path)){"无效的文件位置，或目录授权已失效"}
        val root=path.substringBefore('/')
        if(!root.startsWith("tree-"))return null
        val uri=Uri.parse(checkNotNull(grants.getString(prefix+root,null)))
        val permission=resolver.persistedUriPermissions.firstOrNull {it.uri==uri && it.isReadPermission}
        checkNotNull(permission){"授权已失效，请重新选择目录"}
        return DeviceFilesTree(resolver,uri,root,permission.isWritePermission && grants.getBoolean("write.$prefix"+root,false))
    }

    private fun disk(path:String)=DeviceFilesDisk(nativeRoot(path.substringBefore('/')),path)
    override fun stat(path:String):WorkEntry?{
        if(path.isEmpty())return WorkEntry("",true,0,0)
        val tree=tree(path)
        return if(tree!=null)tree.stat(path) else disk(path).metadata()
    }
    override fun list(path:String):List<DeviceEntry>{
        if(path.isEmpty())return roots()
        return (tree(path)?.list(path) ?: disk(path).list()).sortedWith(order)
    }

    override fun read(path:String):ByteArray?{
        require('/' in path){"请选择文件"}
        val tree=tree(path)
        return if(tree!=null)tree.read(path) else disk(path).read()
    }

    fun replace(path:String,expected:ByteArray?,next:ByteArray?)=synchronized(publishing){
        require('/' in path && (next?.size ?: 0)<=deviceFileLimit){"请选择 8 MiB 以内的文件"}
        val tree=tree(path)
        if(tree!=null)tree.replace(path,expected,next) else disk(path).replace(expected,next)
    }

    fun mkdir(path:String)=synchronized(publishing){
        require('/' in path){"不能修改根目录"}
        val tree=tree(path)
        if(tree!=null)tree.mkdir(path) else disk(path).mkdir()
    }

    fun checkRemoval(path:String,removals:Set<String>,fresh:Boolean=false){
        require('/' in path){"不能删除根目录"}
        check(tree(path)==null){"此提供方无法保证只删除空目录，请在系统文件管理器中操作"}
        check(fresh || disk(path).onlyContains(removals)){"文件夹已有内容，不能撤销创建"}
    }

    fun rmdir(path:String)=synchronized(publishing){
        require('/' in path){"不能删除根目录"}
        check(tree(path)==null){"此提供方无法保证只删除空目录，请在系统文件管理器中操作"}
        disk(path).rmdir()
    }
}
