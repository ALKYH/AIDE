package com.alky.aide

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Process
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val vdLaunch=10
internal const val vdPreview=11
internal const val vdConfirm=12
internal const val vdMaxFrame=256*1024
internal const val vdProtocol=0x56443101

internal interface VirtualScreenTransport:Closeable {
    val alive:Boolean
    fun open():Int
    fun call(op:Int,pkg:String,uid:Int,x:Int,y:Int,endX:Int,endY:Int):ByteArray
}

/** Blocking, single owner API. The model never chooses the display or supplies a command. */
internal class VirtualScreen internal constructor(private val transport:VirtualScreenTransport,val id:Int){
    init {check(id>0){"虚拟屏幕无效"}}
    val ready:Boolean get()=transport.alive
    private fun send(op:Int,pkg:String,uid:Int,x:Int=0,y:Int=0,endX:Int=0,endY:Int=0):ByteArray {
        check(ready){"虚拟屏幕服务已断开"}
        return transport.call(op,pkg,uid,x,y,endX,endY)
    }
    fun launch(target:SkyTarget){send(vdLaunch,target.pkg,target.uid)}
    fun confirm(pkg:String,uid:Int){send(vdConfirm,pkg,uid)}
    fun inject(pkg:String,uid:Int,op:Int,x:Int=0,y:Int=0,endX:Int=0,endY:Int=0){
        require(op==1 || op==2 || op==4)
        send(op,pkg,uid,x,y,endX,endY)
    }
    fun preview(pkg:String,uid:Int):ByteArray?=send(vdPreview,pkg,uid).takeIf {it.isNotEmpty()}
}

private val screenInUse=AtomicBoolean()

internal suspend fun <T> withVirtualScreen(context:Context,channel:String,block:suspend (VirtualScreen)->T):T {
    check(Build.VERSION.SDK_INT>=34){"虚拟屏幕需要 Android 14 或更高版本"}
    require(channel in setOf("Shizuku","ShizukuRoot","Root")){"请选择 Shizuku 或 Root"}
    check(screenInUse.compareAndSet(false,true)){"已有虚拟屏幕在运行"}
    try {
        val app=context.applicationContext
        return withContext(Dispatchers.IO){
            if(channel=="Root" && !DeviceAccess.rootBroker()){
                RootScreen(app).use {service->
                    val screen=VirtualScreen(service,service.open())
                    ensureActive()
                    block(screen)
                }
            }else brokerScreen(app,if(channel=="Shizuku")2000 else 0,block)
        }
    }finally {screenInUse.set(false)}
}

private suspend fun <T> brokerScreen(app:Context,expected:Int,block:suspend (VirtualScreen)->T):T {
    check(DeviceAccess.brokerReady()){DeviceAccess.brokerStatus()}
    check(Shizuku.getUid()==expected){"Shizuku 身份已更改，请重新选择授权通道"}
    val server=Shizuku.getBinder()
    val args=Shizuku.UserServiceArgs(ComponentName(app,VirtualScreenService::class.java))
        .processNameSuffix("phone_display").daemon(false).version(2)
    var connection:ServiceConnection?=null
    val connected=AtomicBoolean()
    try {
        val binder=withContext(Dispatchers.Main.immediate){
            withTimeoutOrNull(15000){suspendCancellableCoroutine<IBinder>{wait->
                val service=object:ServiceConnection {
                    override fun onServiceConnected(name:ComponentName?,binder:IBinder?){
                        if(!wait.isActive)return
                        if(binder!=null && binder.pingBinder()){
                            connected.set(true)
                            wait.resume(binder)
                        }else wait.resumeWithException(IllegalStateException("虚拟屏幕服务未就绪"))
                    }
                    override fun onServiceDisconnected(name:ComponentName?){
                        connected.set(false)
                        if(wait.isActive)wait.resumeWithException(IllegalStateException("虚拟屏幕服务已断开"))
                    }
                }
                connection=service
                Shizuku.bindUserService(args,service)
            }} ?: error("连接虚拟屏幕超时")
        }
        val remote=IVirtualScreen.Stub.asInterface(binder)
        val owner=Binder()
        val transport=object:VirtualScreenTransport {
            override val alive get()=connected.get() && Shizuku.getBinder()===server && binder.isBinderAlive && runCatching {
                DeviceAccess.brokerReady() && Shizuku.getUid()==expected
            }.getOrDefault(false)
            override fun open()=remote.open(owner,expected)
            override fun call(op:Int,pkg:String,uid:Int,x:Int,y:Int,endX:Int,endY:Int):ByteArray =
                remote.request(owner,op,pkg,uid,x,y,endX,endY)
            override fun close(){
                connected.set(false)
                runCatching {remote.release(owner)}
            }
        }
        return transport.use {
            val screen=VirtualScreen(it,it.open())
            currentCoroutineContext().ensureActive()
            block(screen)
        }
    } finally {
        withContext(NonCancellable+Dispatchers.Main.immediate){
            connection?.let {
                // Detach the callback before requesting removal. A subsequent task may
                // bind before Shizuku delivers the old service death notification.
                runCatching {Shizuku.unbindUserService(args,it,false)}
                if(Shizuku.getBinder()===server)runCatching {Shizuku.unbindUserService(args,it,true)}
            }
        }
    }
}

// A dedicated process and two anonymous pipes. No listening socket, writable dex
// or credential is created. The process dies on EOF even if the app is killed.
private class RootScreen(context:Context):VirtualScreenTransport {
    private val proc:java.lang.Process
    private val input:DataInputStream
    private val output:DataOutputStream
    private val closed=AtomicBoolean()
    private val watchdog=java.util.concurrent.ScheduledThreadPoolExecutor(1) {r->
        Thread(r,"phone-display-timeout").apply {isDaemon=true}
    }.apply {removeOnCancelPolicy=true}
    init {
        val command=listOf("/system/bin/env","CLASSPATH="+context.applicationInfo.sourceDir,
            "/system/bin/app_process","/",VirtualScreenMain::class.java.name)
        val su=if(Build.HARDWARE=="ranchu" && File("/system/xbin/su").isFile)
            listOf("/system/xbin/su","0")+command else ProjectCommands.rootCommand(command)
        proc=try {ProcessBuilder(su).redirectError(File("/dev/null")).start()}
            catch(_:java.io.IOException){error("无法启动 Root 服务，请在权限管理器中授权或连接 Shizuku")}
        input=DataInputStream(proc.inputStream.buffered())
        output=DataOutputStream(proc.outputStream.buffered())
    }
    override val alive get()=!closed.get() && proc.isAlive
    @Synchronized private fun <T> exchange(timeout:Long,block:()->T):T {
        check(alive){"Root 虚拟屏幕服务已断开"}
        val timer=watchdog.schedule({proc.destroyForcibly();Unit},timeout,java.util.concurrent.TimeUnit.SECONDS)
        try {return block()}
        catch(_:java.io.IOException){proc.destroyForcibly();error("Root 虚拟屏幕通道已断开，请检查 Root 授权")}
        finally {timer.cancel(false)}
    }
    private fun readHeader():Int {
        check(input.readInt()==vdProtocol){"Root 虚拟屏幕协议不兼容"}
        val value=input.readInt()
        if(value<0)error(input.readUTF())
        return value
    }
    override fun open()=exchange(30){
        output.writeInt(vdProtocol)
        output.writeInt(Process.myUid())
        output.flush()
        readHeader()
    }
    override fun call(op:Int,pkg:String,uid:Int,x:Int,y:Int,endX:Int,endY:Int)=exchange(12){
        output.writeInt(op)
        output.writeUTF(pkg)
        output.writeInt(uid)
        output.writeInt(x)
        output.writeInt(y)
        output.writeInt(endX)
        output.writeInt(endY)
        output.flush()
        val size=readHeader()
        require(size in 0..vdMaxFrame)
        ByteArray(size).also {input.readFully(it)}
    }
    override fun close(){
        if(!closed.compareAndSet(false,true))return
        runCatching {proc.outputStream.close()}
        runCatching {if(!proc.waitFor(1600,java.util.concurrent.TimeUnit.MILLISECONDS))proc.destroyForcibly()}
        runCatching {input.close()}
        watchdog.shutdownNow()
    }
}
