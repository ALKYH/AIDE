package com.alky.aide

import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object CPython {
    const val pkg = "com.alky.aide.python"
    const val version = "3.13.16-3"
    private val service by lazy { ComponentName(pkg, "$pkg.PythonService") }

    fun isCurrent(code: Long, name: String?) = code == 3L && name == version

    // v3 adds negotiated filesystem frames on the same Binder socket. Only offer the current APK for installation.
    fun isSupported(code: Long, name: String?) =
        isCurrent(code, name) || (code == 2L && name == "3.13.16-2") || (code == 1L && name == "3.13.16-1")

    fun installed(ctx: Context): Boolean = installedVersion(ctx) != null

    fun installedVersion(ctx: Context): String? {
        val pm = ctx.packageManager
        return try {
            val info = pm.getServiceInfo(service, 0)
            val app = pm.getPackageInfo(pkg, 0)
            check(pm.checkSignatures(ctx.packageName, pkg) == PackageManager.SIGNATURE_MATCH &&
                info.flags and ServiceInfo.FLAG_ISOLATED_PROCESS != 0 && info.permission == "$pkg.RUN" &&
                isSupported(app.longVersionCode, app.versionName)) { "CPython 组件签名、版本或隔离配置不匹配" }
            app.versionName
        } catch (_: PackageManager.NameNotFoundException) { null }
    }

    fun selected(ctx: Context, prefs: SharedPreferences): Boolean =
        when (prefs.getString("pythonEngine", "自动")) {
            "MicroPython" -> false
            "CPython" -> installed(ctx).also { check(it) { "请先安装 CPython 组件或选择自动模式" } }
            else -> installed(ctx)
        }

    private suspend fun connect(ctx: Context, intent: Intent, ready: (ServiceConnection) -> Unit): IBinder =
        suspendCancellableCoroutine { cont ->
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (cont.isActive) cont.resume(binder)
                }
                override fun onServiceDisconnected(name: ComponentName) {
                    if (cont.isActive) cont.resumeWithException(PythonStartFailure("隔离服务已断开"))
                }
                override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
                override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
            }
            val instance = "py" + UUID.randomUUID().toString().replace("-", "")
            ready(connection)
            if (!ctx.bindIsolatedService(intent, Context.BIND_AUTO_CREATE, instance, ctx.mainExecutor, connection))
                throw PythonStartFailure("系统未能连接隔离服务")
        }

    // The v3 worker already accepts a duplex channel. Until this bootstrap asks
    // for the program, the isolated process has never received any user code.
    const val bootstrap = "exec(compile(__import__('__main__').file_channel(__import__('__main__')._channel)(8,'ready').decode('utf-8'),'<aide>','exec'),{'__name__':'__main__'})"

    private class PythonStartFailure(message:String,cause:Throwable?=null):IllegalStateException(message,cause)
    @Volatile private var preferComponent = false

    private fun launchIntent(ctx:Context, local:Boolean, expected:String):Intent {
        val pm=ctx.packageManager
        val info=pm.getServiceInfo(service,0)
        check(installedVersion(ctx)==expected && info.enabled && info.applicationInfo.enabled &&
            ctx.checkSelfPermission("$pkg.RUN")==PackageManager.PERMISSION_GRANTED) {
            "CPython 组件或权限已变化，请在 Python 沙箱中检查安装状态"
        }
        if(!local)return Intent().setComponent(service)
        val self=ComponentName(ctx,com.alky.aide.python.PythonService::class.java)
        val isolated=pm.getServiceInfo(self,0)
        check(!isolated.exported && isolated.flags and ServiceInfo.FLAG_ISOLATED_PROCESS!=0)
        return Intent().setComponent(self)
            .putExtra("runtimeApk",info.applicationInfo.sourceDir)
            .putExtra("runtimeLib",info.applicationInfo.nativeLibraryDir)
    }

    suspend fun run(ctx:Context, request:ByteArray, wheels:List<ByteArray>, files:PythonFileBridge?,
                    seconds:Int, versionName:String, program:ByteArray?, authorize:()->Unit):String {
        val primary=versionName==version && !preferComponent
        suspend fun start(local:Boolean):String {
            authorize()
            val intent=launchIntent(ctx,local,versionName)
            var connection:ServiceConnection?=null
            try {
                val binder=withTimeoutOrNull(6000L) { connect(ctx,intent) {connection=it} }
                    ?: throw PythonStartFailure("等待隔离服务连接超时")
                val (host,worker)=ParcelFileDescriptor.createSocketPair()
                return host.use {
                    worker.use {
                        val parcel=Parcel.obtain()
                        try {
                            parcel.writeInterfaceToken("com.alky.aide.python.v1")
                            worker.writeToParcel(parcel,0)
                            if(!binder.transact(IBinder.FIRST_CALL_TRANSACTION,parcel,null,IBinder.FLAG_ONEWAY))
                                throw PythonStartFailure("隔离通道未就绪")
                        } catch(e:android.os.DeadObjectException) {
                            throw PythonStartFailure("隔离服务启动中断",e)
                        } finally {parcel.recycle()}
                    }
                    exchange(host,request,wheels,files,seconds,program) {
                        authorize()
                        if(versionName==version)preferComponent=!local
                    }
                }
            } finally {
                connection?.let { try { ctx.unbindService(it) } catch(_:IllegalArgumentException) { /* not bound */ } }
            }
        }
        // Select a different isolation host only if startup failed before code
        // delivery. Interpreter errors, cancellation and tool calls never repeat.
        return try { start(primary) } catch (first:PythonStartFailure) {
            if (versionName!=version)throw first
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            try { start(!primary) } catch (last:PythonStartFailure) {
                throw IllegalStateException("CPython 隔离环境未就绪：${first.message}；${last.message}。请在 Python 沙箱中自检。",last)
            }
        }
    }

    private data class Frame(val op: Int, val path: String, val data: ByteArray)

    private suspend fun receive(socket: ParcelFileDescriptor, input: DataInputStream, send: () -> Unit): Frame =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                runCatching { Os.shutdown(socket.fileDescriptor, OsConstants.SHUT_RDWR) }
            }
            Dispatchers.IO.dispatch(cont.context) {
                try {
                    send()
                    val size = input.readInt()
                    if (size > 0) {
                        require(size <= 800 * 1024) { "CPython 回执过大" }
                        cont.resume(Frame(0, "", ByteArray(size).also { input.readFully(it) }))
                    } else {
                        // No JSON parser or alloc based on an unchecked length. The isolated
                        // process can synthesize arbitrary frames, even on guest failure.
                        require(size in -8..-1)
                        val pathSize = input.readInt()
                        val contentSize = input.readInt()
                        require(pathSize in 1..2048 && contentSize in 0..(32 shl 20))
                        require(size == -4 || contentSize == 0)
                        val path = ByteArray(pathSize).also { input.readFully(it) }
                            .decodeToString(throwOnInvalidSequence = true)
                        val data = ByteArray(contentSize).also { input.readFully(it) }
                        cont.resume(Frame(-size, path, data))
                    }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        }

    private suspend fun exchange(socket: ParcelFileDescriptor, request: ByteArray,
                                 wheels: List<ByteArray>, files: PythonFileBridge?, seconds: Int,
                                 program:ByteArray?, authorize:()->Unit): String {
        val out = DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(socket))
        val input = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(socket))
        var starting = program!=null
        var remaining = if(starting) 18_000_000_000L else seconds * 1_000_000_000L
        if(!starting)authorize()
        var response: ByteArray? = null
        while (remaining > 0) {
            val start = System.nanoTime()
            val data = response
            val frame = try { withTimeoutOrNull((remaining + 999999L) / 1000000L) {
                receive(socket, input) {
                    if (data == null) {
                        if (files != null || program!=null) out.writeInt(-3)
                        out.writeInt(request.size)
                        out.write(request)
                        out.writeInt(wheels.size)
                        wheels.forEach { out.writeInt(it.size); out.write(it) }
                    } else {
                        out.writeInt(data.size)
                        out.write(data)
                    }
                    out.flush()
                }
            } } catch (e:java.io.IOException) {
                if(starting)throw PythonStartFailure("解释器初始化中断",e)
                throw IllegalStateException("CPython 执行中断，为避免重复操作未重新执行",e)
            } ?: break
            remaining -= System.nanoTime() - start
            if (frame.op == 0) return frame.data.decodeToString(throwOnInvalidSequence = true)
            if (frame.op == 8) {
                check(starting && frame.path=="ready" && program!=null) { "无效的 CPython 就绪信号" }
                authorize()
                starting=false
                response=program
                remaining=seconds * 1_000_000_000L
                continue
            }
            // Mount creation may look up /work/output and /work/.aide. Only
            // metadata is allowed until the interpreter has requested the code.
            check(!starting || frame.op==1) { "初始化期间不允许文件操作" }
            if(files==null && frame.path.startsWith("/input") && frame.op in 1..2){
                response=(if(frame.op==1)"null" else "{}").toByteArray()
                continue
            }
            // The guest is blocked in read while an Android approval is pending.
            // Never charge that user wait against the interpreter time budget.
            response = checkNotNull(files).handle(frame.op, frame.path, frame.data)
        }
        if(starting)throw PythonStartFailure("解释器初始化超时")
        error("Python 执行超时（$seconds 秒），进程已关闭")
    }
}
