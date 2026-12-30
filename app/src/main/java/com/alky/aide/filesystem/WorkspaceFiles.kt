package com.alky.aide

import com.alky.aide.engine.FileModeRequest
import com.alky.aide.engine.FileScope
import com.alky.aide.engine.FileSignal
import com.alky.aide.engine.FileSystem
import com.alky.aide.engine.WorkEntry
import com.alky.aide.engine.WorkEvent
import com.alky.aide.engine.WorkHandle

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.write

internal object Workspaces {
    private val locks=ConcurrentHashMap<String,ReentrantReadWriteLock>()
    fun lock(project:String)=locks.computeIfAbsent(project){ReentrantReadWriteLock(true)}
    fun watch(project:String,path:String="")=ExecutionEvents.watch(project,path)
    fun notify(project:String,event:WorkEvent)=ExecutionEvents.file(project,event)
}

/** Scoped handles take a private version, then publish with a compare-and-set on close.
 * All methods are blocking. Only the caller owning the grants may create this adapter. */
internal class WorkspaceFiles(
    private val ws:Workspace,private val device:DeviceTurn?=null,private val author:DeviceAuthor?=null,
    private val snapshots:TurnSnapshots?=null
):FileSystem {
    private val root=ws.root.canonicalFile
    private fun exact(path:String):File {
        FileScope.validate(path,true)
        check(!ws.isDeviceProject){"全局访问需要明确的目录授权"}
        check(WorkspaceStorage.prefs(ws.context).getString("root."+ws.projectId,null)==ws.root.path &&
            root==ws.root.canonicalFile && root.isDirectory){"工作区位置已改变"}
        if(path.isEmpty())return root
        val file=File(root,path)
        require(ws.file(path)==file && !Files.isSymbolicLink(file.toPath())){"不能访问链接或路径别名"}
        return file
    }
    override fun stat(path:String):WorkEntry? {
        FileScope.validate(path,true)
        if(device!=null)return device.scopedStat(path)
        val file=exact(path)
        if(!file.exists())return null
        require(file.isFile || file.isDirectory){"不是普通文件或目录"}
        return WorkEntry(path,file.isDirectory,file.length(),file.lastModified())
    }
    override fun list(path:String):List<WorkEntry>{
        FileScope.validate(path,true)
        if(device!=null)return device.scopedList(path)
        val dir=exact(path)
        return Files.newDirectoryStream(dir.toPath()).use {entries->
            entries.asSequence().filter {it.toFile().isWorkspaceEntry()}.mapNotNull {p->
                val f=p.toFile()
                if(!f.isFile && !f.isDirectory)null else WorkEntry(f.relativeTo(root).invariantSeparatorsPath,
                    f.isDirectory,f.length(),f.lastModified())
            }.toList()
        }
    }
    fun watch(path:String="")=Workspaces.watch(ws.projectId,path)
    private fun checkedLength(size:Long,limit:Int):Int {
        require(size in 0..limit.toLong()){
            if(limit==2*1024*1024)uiString(R.string.work_choose_a_utf_8_text_file)
            else uiString(R.string.wb_too_large,limit)
        }
        return size.toInt()
    }

    fun read(path:String,limit:Int=32*1024*1024):ByteArray?{
        FileScope.validate(path)
        if(device!=null)return device.pythonBytes(path)?.also {checkedLength(it.size.toLong(),limit)}
        val f=exact(path)
        if(!f.exists())return null
        require(f.isFile){uiString(R.string.wb_regular)}
        checkedLength(f.length(),limit)
        return Files.newInputStream(f.toPath(),NOFOLLOW_LINKS).use {input->
            val result=ByteArray(checkedLength(f.length(),limit))
            java.io.DataInputStream(input).readFully(result)
            check(input.read()==-1){uiString(R.string.wb_read_changed)}
            result
        }
    }
    fun text(path:String):String {
        val bytes=requireNotNull(read(path,2*1024*1024)){uiString(R.string.wb_file_missing)}
        require(0.toByte() !in bytes){uiString(R.string.wb_binary)}
        return bytes.decodeToString(throwOnInvalidSequence=true)
    }
    fun commitText(path:String,before:String?,after:String)=commit(path,before?.toByteArray(),after.toByteArray())
    fun commit(path:String,before:ByteArray?,after:ByteArray?):Unit=ws.checkoutLock.write {
        FileScope.validate(path)
        require((after?.size ?: 0)<=32*1024*1024){"单个文件超过 32 MiB"}
        if(before.contentEquals(after))return@write
        if(device!=null)device.pythonWrite(path,before,after,checkNotNull(author))
        else {
            val file=exact(path)
            fun verify(){check(read(path).contentEquals(before)){"$path 在执行期间发生变化，请重新读取"}}
            verify()
            ws.invalidateBuild()
            file.parentFile!!.mkdirs()
            val temp=after?.let { File.createTempFile(".aide-publish-",null,file.parentFile) }
            try{
                if(temp!=null){
                    temp.outputStream().use {it.write(after);it.fd.sync()}
                    if(file.canExecute())temp.setExecutable(true,true)
                }
                fun publish(){
                    verify()
                    if(temp==null)Files.delete(file.toPath())
                    else if(before==null)Files.move(temp.toPath(),file.toPath())
                    else Files.move(temp.toPath(),file.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
                }
                if(snapshots!=null && author!=null) {
                    snapshots.begin(author.thread,author.turn)
                    snapshots.writeBytes(author.thread,author.turn,path,before,after,author.call,save=::publish)
                }else publish()
            }finally {temp?.delete()}
        }
        signal(path,when {after==null->FileSignal.Removed;before==null->FileSignal.Created;else->FileSignal.Modified},after?.size?.toLong() ?: 0)
    }
    fun created(path:String,size:Long)=signal(path,FileSignal.Created,size)
    fun publish(path:String,temp:File){
        val target=exact(path)
        val size=temp.length()
        fun install(){
            check(!Files.exists(exact(path).toPath(),NOFOLLOW_LINKS)){"目标文件已存在"}
            Files.move(temp.toPath(),target.toPath())
        }
        if(snapshots!=null && author!=null){
            snapshots.begin(author.thread,author.turn)
            snapshots.writeBytes(author.thread,author.turn,path,null,null,author.call,temp,::install)
        }else install()
        created(path,size)
    }
    // This instance belongs to a single blocking publication under the checkout lock.
    // Keep fully compensated batches out of the editor and the task's write totals.
    private var pendingEvents:MutableList<WorkEvent>?=null
    fun publishBatch(block:()->Unit){
        check(ws.checkoutLock.isWriteLockedByCurrentThread && pendingEvents==null)
        val pending=mutableListOf<WorkEvent>()
        pendingEvents=pending
        try{
            block()
        }catch(failure:Throwable){
            if(failure.suppressed.isNotEmpty())pending.forEach(::emit)
            throw failure
        }finally{pendingEvents=null}
        pending.forEach(::emit)
    }
    private fun signal(path:String,kind:FileSignal,size:Long=0){
        val origin=author?.let {TaskLedger.origin(ws.projectId,it)}
        val event=WorkEvent(path,kind,origin,size)
        if(pendingEvents?.add(event)!=true)emit(event)
    }
    private fun emit(event:WorkEvent){
        Workspaces.notify(ws.projectId,event)
        event.origin?.let {TaskLedger.changed(event,it)}
    }
    override fun mkdir(path:String):Unit=directory(path,true)
    override fun rmdir(path:String):Unit=directory(path,false)
    private fun directory(path:String,create:Boolean):Unit=ws.checkoutLock.write {
        FileScope.validate(path)
        if(device!=null)device.changeDirectory(path,create,checkNotNull(author))
        else{
            val f=exact(path)
            fun apply(){
                if(create)Files.createDirectory(f.toPath()) else {
                    require(f.isDirectory){"不是目录"}
                    Files.delete(f.toPath())
                }
            }
            if(snapshots!=null && author!=null){
                snapshots.begin(author.thread,author.turn)
                snapshots.directory(author.thread,author.turn,path,create,author.call,::apply)
            }else apply()
        }
        signal(path,if(create)FileSignal.Created else FileSignal.Removed)
    }
    override fun rename(from:String,to:String):Unit=ws.checkoutLock.write {
        val bytes=requireNotNull(read(from))
        require(stat(to)==null){"目标已存在"}
        if(device!=null){
            device.moveFile(from,to,bytes,checkNotNull(author))
            signal(from,FileSignal.Removed)
            signal(to,FileSignal.Created,bytes.size.toLong())
        }else{
            commit(to,null,bytes)
            try{commit(from,bytes,null)}catch(e:Exception){
                runCatching {commit(to,bytes,null)}.onFailure(e::addSuppressed)
                throw e
            }
        }
    }
    override fun delete(path:String)=commit(path,requireNotNull(read(path)),null)
    override fun open(path:String,mode:FileModeRequest):WorkHandle {
        val before=read(path)
        if(mode==FileModeRequest.Read)requireNotNull(before){"文件不存在"}
        val tmp=File.createTempFile("handle-",null,ws.context.cacheDir)
        val file=RandomAccessFile(tmp,"rw")
        check(tmp.delete()){"无法创建临时文件"}
        return object:WorkHandle {
            private var closed=false
            init {
                if(before!=null && mode!=FileModeRequest.Write)file.write(before)
                if(mode!=FileModeRequest.Append)file.seek(0)
            }
            override val size get()=file.length()
            override fun seek(offset:Long)=file.seek(offset)
            override fun read(buffer:ByteArray)=file.read(buffer)
            override fun write(data:ByteArray){
                check(mode!=FileModeRequest.Read)
                if(mode==FileModeRequest.Append)file.seek(size)
                require(file.filePointer+data.size<=32L*1024*1024)
                file.write(data)
            }
            override fun close(){
                if(closed)return
                try{
                    if(mode!=FileModeRequest.Read){
                        val result=ByteArray(size.toInt())
                        file.seek(0)
                        file.readFully(result)
                        commit(path,before,result)
                    }
                }finally{discard()}
            }
            override fun discard(){closed=true;file.close()}
        }
    }
}
