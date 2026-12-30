package com.alky.aide

import com.alky.aide.engine.WorkEntry

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.*
import android.system.StructStat
import java.io.File
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.UUID

private const val changed="文件已在其他位置改变，请刷新后重试"

/** Android exposes no public openat. Keep a descriptor for each parent
 * transition, open every child with NOFOLLOW, then pin the final directory
 * through /proc/self/fd while doing the compare, rename and read-back. */
internal class DeviceFilesDisk(private val root:File,private val path:String){
    private val relative=path.split('/').drop(1)
    private val name get()=relative.last()
    private val flags=O_NOFOLLOW or O_NONBLOCK or O_CLOEXEC

    private fun directory(path:String):ParcelFileDescriptor{
        val fd=Os.open(path,O_RDONLY or flags,0)
        try {
            check(S_ISDIR(Os.fstat(fd).st_mode)){"不是目录"}
            return ParcelFileDescriptor.dup(fd)
        }finally {Os.close(fd)}
    }

    private fun <T> inside(parts:List<String>,block:(File)->T):T{
        check(root.canonicalFile==root.absoluteFile){"文件位置已改变，请重新选择目录"}
        var folder=directory(root.path)
        try {
            for(part in parts){
                val next=directory("/proc/self/fd/${folder.fd}/$part")
                folder.close()
                folder=next
            }
            return block(File("/proc/self/fd/${folder.fd}"))
        }finally {folder.close()}
    }

    private fun <T> parent(block:(File)->T)=inside(relative.dropLast(1),block)
    private fun stat(file:File):StructStat?=try{Os.lstat(file.path)}catch(e:ErrnoException){
        if(e.errno==ENOENT)null else throw e
    }
    private fun StructStat.same(other:StructStat?)=other!=null && st_dev==other.st_dev && st_ino==other.st_ino

    /** Pin the exact parent and stat the selected leaf. A scoped lookup must
     * not enumerate its siblings, read bytes, or follow a replaced symlink. */
    fun metadata():WorkEntry?=try {
        if(relative.isEmpty())inside(relative){dir->
            WorkEntry(path,true,0L,Os.stat(dir.path).st_mtime*1000)
        }else parent {dir->
            if(name.startsWith(".aide-publish-"))return@parent null
            val target=File(dir,name)
            val info=stat(target) ?: return@parent null
            val folder=S_ISDIR(info.st_mode)
            if(!folder && (!S_ISREG(info.st_mode) || info.st_nlink!=1L))return@parent null
            if(!target.canRead())return@parent null
            WorkEntry(path,folder,if(folder)0L else info.st_size,info.st_mtime*1000)
        }
    }catch(e:ErrnoException){
        if(e.errno==ENOENT && root.isDirectory)null else throw e
    }

    fun list():List<DeviceEntry> = inside(relative){dir->
        val children=checkNotNull(dir.list()){"无法访问文件夹，请检查存储挂载与授权"}
        val canPublish=dir.canWrite()
        children.mapNotNull {child->
            if(Thread.interrupted())throw InterruptedIOException("浏览已取消")
            if(!deviceName(child) || child.startsWith(".aide-publish-"))return@mapNotNull null
            val target=File(dir,child)
            val info=try{stat(target)}catch(e:ErrnoException){
                if(e.errno!=EACCES && e.errno!=EPERM)throw e
                return@mapNotNull DeviceEntry("$path/$child",child,true,detail="访问受限",available=false)
            } ?: return@mapNotNull null
            val sub=S_ISDIR(info.st_mode)
            if(!sub && (!S_ISREG(info.st_mode) || info.st_nlink!=1L))return@mapNotNull null
            val restricted=relative.size==1 && path.substringBefore('/')!="home" &&
                relative.first().equals("Android",true) && (child.equals("data",true) || child.equals("obb",true))
            val readable=!restricted && target.canRead()
            val writable=readable && target.canWrite()
            DeviceEntry("$path/$child",child,sub,if(sub)0 else info.st_size,info.st_mtime*1000,
                writable && (sub || canPublish),if(readable)"" else "访问受限",available=readable,
                deletable=writable && canPublish)
        }
    }

    private data class Snapshot(val bytes:ByteArray,val info:StructStat)
    private fun snapshot(file:File):Snapshot?{
        val original=stat(file) ?: return null
        require(S_ISREG(original.st_mode) && original.st_nlink==1L){"只允许读取普通文件"}
        require(original.st_size<=deviceFileLimit){"仅支持 8 MiB 以内的文件"}
        val fd=Os.open(file.path,O_RDONLY or flags,0)
        try {
            val before=Os.fstat(fd)
            check(original.same(before) && S_ISREG(before.st_mode)) {changed}
            val data=ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd)).deviceBytes()
            val after=Os.fstat(fd)
            check(data.size.toLong()==before.st_size && before.st_size==after.st_size &&
                before.st_mtim==after.st_mtim && before.st_ctim==after.st_ctim && before.same(stat(file))){changed}
            return Snapshot(data,after)
        }finally {Os.close(fd)}
    }

    fun read():ByteArray?=try {
        parent {snapshot(File(it,name))?.bytes}
    }catch(e:ErrnoException){
        if(e.errno==ENOENT && root.isDirectory)null else throw e
    }

    private fun exclusive(file:File,bytes:ByteArray,original:StructStat?):StructStat{
        val fd=Os.open(file.path,O_WRONLY or O_CREAT or O_EXCL or flags,0x180)
        try {
            val created=Os.fstat(fd)
            try {
                var offset=0
                while(offset<bytes.size){
                    val count=Os.write(fd,bytes,offset,bytes.size-offset)
                    check(count>0){"文件写入不完整"}
                    offset+=count
                }
                if(original!=null && (created.st_mode and 0x1ff)!=(original.st_mode and 0x1ff))
                    Os.fchmod(fd,original.st_mode and 0x1ff)
                Os.fsync(fd)
            }catch(e:Exception){
                if(created.same(stat(file)))file.delete()
                throw e
            }
            return created
        }finally {Os.close(fd)}
    }

    fun replace(expected:ByteArray?,next:ByteArray?){
        if(expected==null && next==null){
            check(read()==null){changed}
            return
        }
        parent {dir->
            val target=File(dir,name)
            val original=snapshot(target)
            check(expected.contentEquals(original?.bytes)){changed}
            if(expected.contentEquals(next))return@parent
            check(original==null || target.canWrite()){"目标文件只读"}
            if(next==null){
                check(original!=null && original.info.same(stat(target))){changed}
                Files.delete(target.toPath())
            }else{
                val stage=File(dir,".aide-publish-"+UUID.randomUUID())
                val ready=exclusive(stage,next,original?.info)
                try {
                    val current=snapshot(target)
                    check(expected.contentEquals(current?.bytes) && ready.same(stat(stage))){changed}
                    if(original==null){
                        // A competing create must never be replaced. Most Android
                        // shared volumes prohibit links. Reserve the name there.
                        try {
                            Os.link(stage.path,target.path)
                        }catch(e:ErrnoException){
                            if(e.errno !in setOf(EPERM,EACCES,EOPNOTSUPP,ENOSYS,EXDEV))throw e
                            val reservation=exclusive(target,byteArrayOf(),null)
                            try {
                                check(reservation.same(stat(target)) && stat(target)?.st_size==0L){changed}
                                Os.rename(stage.path,target.path)
                            }catch(failure:Exception){
                                if(reservation.same(stat(target)) && stat(target)?.st_size==0L)target.delete()
                                throw failure
                            }
                        }
                    }else{
                        check(original.info.same(current?.info) && original.info.same(stat(target))){changed}
                        Os.rename(stage.path,target.path)
                    }
                }finally {
                    if(ready.same(stat(stage)))stage.delete()
                }
            }
        }
        check(read().contentEquals(next)){"写入后的文件与预期不同，请重新检查"}
    }

    fun mkdir()=parent {dir->
        val child=File(dir,name)
        Os.mkdir(child.path,0x1c0)
        check(stat(child)?.let {S_ISDIR(it.st_mode)}==true){"目录创建失败"}
    }

    // A listing for the UI deliberately omits links, reserved names and
    // temporary files. Undo must still count every entry before removing any.
    fun onlyContains(removals:Set<String>)=inside(relative){dir->
        checkNotNull(dir.list()){"目录不可访问"}.all {child->"$path/$child" in removals}
    }

    fun rmdir()=parent {dir->
        val child=File(dir,name)
        val old=stat(child)
        check(old!=null && S_ISDIR(old.st_mode)){"请选择普通目录"}
        check(child.list()?.isEmpty()==true && old.same(stat(child))){"仅可删除空目录"}
        Files.delete(child.toPath())
    }
}
