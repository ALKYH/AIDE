package com.alky.aide

import android.os.Binder
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Only fixed developer operations cross the privilege boundary. */
internal object ProjectCommands {
    private const val perUser = 100000
    fun androidUser(uid:Int) = uid / perUser
    fun install(bytes:Long,user:Int):List<String> {
        require(bytes > 0 && user >= 0)
        return listOf("/system/bin/pm","install","-r","--user",user.toString(),"-S",bytes.toString())
    }
    fun logs(uid:Int,caller:Int):List<String> {
        require(androidUser(uid)==androidUser(caller) && uid % perUser in 10000..19999) {"需要当前用户下的独立应用 UID"}
        return listOf("/system/bin/logcat","-b","main","-b","crash","--uid="+uid,"-d","-v","brief")
    }
    fun directoryArgs(path:String):List<String>{
        require(path.startsWith("/") && path.length<=4096 && path.none {it.isISOControl()} &&
            (path=="/" || path.drop(1).split('/').all {it.isNotEmpty() && it!="." && it!=".."}))
        return listOf("/system/bin/ls","-1Ap",path)
    }
    fun listRoot(path:String,root:Boolean)=execute(directoryArgs(path),root=root)
    fun rootUid()=execute(listOf("/system/bin/id","-u"),root=true)
    fun readLogs(uid:Int,caller:Int,root:Boolean=false)=execute(logs(uid,caller),root=root)

    fun logTail(input:InputStream):String {
        val lines=ArrayDeque<String>()
        var chars=0
        input.bufferedReader().useLines {entries->entries.forEach {entry->
            val line=entry.takeLast(8192)
            lines.addLast(line);chars+=line.length+1
            while(lines.size>120 || chars>49152)chars-=lines.removeFirst().length+1
        }}
        return lines.joinToString("\n")
    }

    private fun <T> worker(block:()->T)=FutureTask(block).also { task ->
        Thread(task,"AIDE-device-io").apply {isDaemon=true;start()}
    }
    fun rootCommand(args:List<String>)=listOf("su","-c","exec "+args.joinToString(" "){"'"+it.replace("'","'\\''")+"'"})
    private fun execute(args:List<String>,input:InputStream?=null,root:Boolean=false):String {
        val cmd=if(root)rootCommand(args) else args
        val process=ProcessBuilder(cmd).redirectErrorStream(true).start()
        try {
            val output=worker {
                if(args.first()=="/system/bin/logcat")return@worker logTail(process.inputStream)
                val captured=ByteArrayOutputStream()
                process.inputStream.use { stream ->
                    val buffer=ByteArray(4096)
                    while(true) {
                        val n=stream.read(buffer)
                        if(n<0)break
                        captured.write(buffer,0,minOf(n,49152-captured.size()))
                    }
                }
                val text=captured.toString("UTF-8")
                if(args.first()=="/system/bin/ls"){
                    if(captured.size()==49152)text.substringBeforeLast('\n',"")+"\n"+DirectoryPage.truncation else text.trimEnd('\n')
                }else text.trim()
            }
            val written=worker {process.outputStream.use {dst->input?.copyTo(dst)}}
            check(process.waitFor(if(input==null)20L else 75L,TimeUnit.SECONDS)) {"设备操作超时"}
            val message=output.get(3,TimeUnit.SECONDS)
            check(process.exitValue()==0){message.lineSequence().take(3).joinToString("\n").take(600).ifBlank {"设备拒绝操作（"+process.exitValue()+"）"}}
            written.get(3,TimeUnit.SECONDS)
            return message
        } finally {process.destroyForcibly()}
    }
    fun installApk(source:InputStream,size:Long,user:Int,root:Boolean=false):String {
        val result=execute(install(size,user),source,root)
        check(result.lineSequence().any {it.trim()=="Success"}) {result.takeLast(600).ifBlank {"系统没有确认安装成功"}}
        return "安装成功"
    }
}

class ProjectDeviceService : IProjectDevice.Stub() {
    override fun destroy() = kotlin.system.exitProcess(0)
    override fun listRoot(path:String):String {
        // Execute under the broker's own identity, with no su fallback.
        val uid=identity()
        check(uid==0 || uid==2000){"不支持当前服务身份"}
        return ProjectCommands.listRoot(path,false)
    }
    override fun identity()=android.os.Process.myUid()
    private val sky=SkyDeviceBridge()
    override fun skyWindow(target:String,uid:Int)=sky.window(target,uid,Binder.getCallingUid())
    override fun skyObserve(target:String,uid:Int,window:String)=sky.observe(target,uid,window,Binder.getCallingUid())
    override fun skyAct(ticket:String,op:Int,x:Int,y:Int,endX:Int,endY:Int,text:String)=
        sky.act(ticket,op,x,y,endX,endY,text,Binder.getCallingUid())
    override fun skyCancel()=sky.cancel()
    override fun skyInterrupt()=sky.interrupt()
    override fun skyForeground()=sky.foreground(Binder.getCallingUid())
    override fun install(apk:ParcelFileDescriptor,bytes:Long,userId:Int):String =
        ParcelFileDescriptor.AutoCloseInputStream(apk).use {input->
            val user=ProjectCommands.androidUser(Binder.getCallingUid())
            require(user==userId)
            ProjectCommands.installApk(input,bytes,user)
        }
    override fun logs(uid:Int)=ProjectCommands.readLogs(uid,Binder.getCallingUid())
}
