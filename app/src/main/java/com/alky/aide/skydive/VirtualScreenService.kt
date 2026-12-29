package com.alky.aide

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Process
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.system.exitProcess

private fun safeScreenError(e:Throwable):String {
    val cause=(e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
    return when(cause){
        is IllegalStateException,is IllegalArgumentException->cause.message.orEmpty().take(140).ifBlank {"虚拟屏幕操作已拒绝"}
        is SecurityException->"系统拒绝虚拟屏幕操作，请检查设备权限"
        else->"此设备的虚拟屏幕接口不可用（"+cause.javaClass.simpleName+"）"
    }
}

/** Root standalone and Shizuku services run outside an application Context.
 * Use the existing ActivityThread if supplied by the service host. */
@Suppress("DEPRECATION")
private fun shellContext():Context {
    check(Process.myUid()==0 || Process.myUid()==2000)
    if(Looper.getMainLooper()==null)Looper.prepareMainLooper()
    // Android 17 framework caches expect ApplicationSharedMemory, normally
    // supplied by bindApplication. Shizuku and standalone app_process hosts
    // don't receive bindApplication. Initialise only an absent process cache.
    if(android.os.Build.VERSION.SDK_INT>=35){
        val shared=runCatching {Class.forName("com.android.internal.os.ApplicationSharedMemory")}.getOrNull()
        if(shared!=null){
            try {shared.getMethod("getInstance").invoke(null)}
            catch(e:java.lang.reflect.InvocationTargetException){
                if(e.targetException !is IllegalStateException)throw e
                val memory=shared.getMethod("create").invoke(null)
                shared.getMethod("setInstance",shared).invoke(null,memory)
            }
        }
    }
    val at=Class.forName("android.app.ActivityThread")
    val thread=at.getMethod("currentActivityThread").invoke(null) ?: at.getMethod("systemMain").invoke(null)
    val system=at.getMethod("getSystemContext").invoke(thread) as Context
    return system.createPackageContext("com.android.shell",0)
}

/** Only AIDE can own this single-use, fixed-purpose Shizuku UserService. */
class VirtualScreenService:IVirtualScreen.Stub() {
    private var owner:IBinder?=null
    private var caller=-1
    private var screen:VirtualScreenEngine?=null
    private val death=IBinder.DeathRecipient {destroy()}

    private inline fun <T> ownIdentity(block:()->T):T {
        val identity=Binder.clearCallingIdentity()
        try {return block()}
        catch(e:Exception){
            val cause=(e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
            android.util.Log.w("AideVirtualScreen",cause.javaClass.simpleName+" "+cause.stackTrace.take(5).joinToString(" | "))
            throw IllegalStateException(safeScreenError(e))
        }
        finally {Binder.restoreCallingIdentity(identity)}
    }

    @Synchronized override fun open(lifetime:IBinder,expectedUid:Int):Int {
        check(owner==null && Process.myUid()==expectedUid && lifetime.isBinderAlive)
        val app=Binder.getCallingUid()
        return ownIdentity {
            val instance=VirtualScreenEngine(shellContext(),app)
            try {
                lifetime.linkToDeath(death,0)
                owner=lifetime
                caller=app
                screen=instance
                instance.id
            } catch(e:Throwable){instance.close();throw e}
        }
    }

    private fun verify(lifetime:IBinder){
        check(owner===lifetime && Binder.getCallingUid()==caller){"虚拟屏幕会话已失效"}
    }
    @Synchronized override fun request(lifetime:IBinder,operation:Int,target:String,uid:Int,x:Int,y:Int,endX:Int,endY:Int):ByteArray {
        verify(lifetime)
        check(lifetime.isBinderAlive)
        return ownIdentity {checkNotNull(screen).call(operation,target,uid,x,y,endX,endY)}
    }
    @Synchronized override fun release(lifetime:IBinder) {
        verify(lifetime)
        ownIdentity {
            runCatching {lifetime.unlinkToDeath(death,0)}
            screen?.close()
            screen=null
        }
    }
    @Synchronized override fun destroy(){
        try {ownIdentity {screen?.close()}}finally {exitProcess(0)}
    }
}

/** app_process entry for an explicitly authorized standalone su session. */
object VirtualScreenMain {
    @JvmStatic fun main(args:Array<String>){
        val input=DataInputStream(FileInputStream(FileDescriptor.`in`).buffered())
        val output=DataOutputStream(FileOutputStream(FileDescriptor.out).buffered())
        fun header(value:Int){output.writeInt(vdProtocol);output.writeInt(value)}
        fun reject(e:Throwable){header(-1);output.writeUTF(safeScreenError(e));output.flush()}
        try {
            check(Process.myUid()==0 && input.readInt()==vdProtocol){"Root 服务身份不符"}
            val app=input.readInt()
            val engine=VirtualScreenEngine(shellContext(),app)
            engine.use {
                header(engine.id)
                output.flush()
                while(true){
                    val op=try {input.readInt()}catch(_:EOFException){break}
                    val pkg=input.readUTF()
                    val uid=input.readInt()
                    val x=input.readInt()
                    val y=input.readInt()
                    val endX=input.readInt()
                    val endY=input.readInt()
                    val reply=try {engine.call(op,pkg,uid,x,y,endX,endY)}
                        catch(e:Exception){reject(e);continue}
                    header(reply.size)
                    output.write(reply)
                    output.flush()
                }
            }
        }catch(e:Exception){runCatching {reject(e)}}
        finally {exitProcess(0)}
    }
}
