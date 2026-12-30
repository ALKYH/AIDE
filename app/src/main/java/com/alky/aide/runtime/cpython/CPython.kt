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

    private suspend fun connect(ctx: Context, ready: (ServiceConnection) -> Unit): IBinder =
        suspendCancellableCoroutine { cont ->
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (cont.isActive) cont.resume(binder)
                }
                override fun onServiceDisconnected(name: ComponentName) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("CPython 连接中断"))
                }
                override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
                override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
            }
            val instance = "py" + UUID.randomUUID().toString().replace("-", "")
            check(ctx.bindIsolatedService(Intent().setComponent(service), Context.BIND_AUTO_CREATE,
                instance, ctx.mainExecutor, connection)) { "无法连接 CPython，请检查组件版本" }
            ready(connection)
        }

    suspend fun run(ctx: Context, request: ByteArray, wheels: List<ByteArray>,
                    files: PythonFileBridge? = null, seconds: Int = 30): String {
        var connection: ServiceConnection? = null
        try {
            val binder = connect(ctx) { connection = it }
            val (local, remote) = ParcelFileDescriptor.createSocketPair()
            local.use {
                remote.use {
                    val parcel = Parcel.obtain()
                    try {
                        parcel.writeInterfaceToken("com.alky.aide.python.v1")
                        remote.writeToParcel(parcel, 0)
                        check(binder.transact(IBinder.FIRST_CALL_TRANSACTION, parcel, null, IBinder.FLAG_ONEWAY))
                    } finally { parcel.recycle() }
                }
                return exchange(local, request, wheels, files, seconds)
            }
        } finally {
            connection?.let { ctx.unbindService(it) }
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
                        require(size in -7..-1)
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
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("CPython 进程中断或回执无效", e))
                }
            }
        }

    private suspend fun exchange(socket: ParcelFileDescriptor, request: ByteArray,
                                 wheels: List<ByteArray>, files: PythonFileBridge?, seconds: Int): String {
        val out = DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(socket))
        val input = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(socket))
        var remaining = seconds * 1_000_000_000L
        var response: ByteArray? = null
        while (remaining > 0) {
            val start = System.nanoTime()
            val data = response
            val frame = withTimeoutOrNull((remaining + 999999L) / 1000000L) {
                receive(socket, input) {
                    if (data == null) {
                        if (files != null) out.writeInt(-3)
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
            } ?: break
            remaining -= System.nanoTime() - start
            if (frame.op == 0) return frame.data.decodeToString(throwOnInvalidSequence = true)
            // The guest is blocked in read while an Android approval is pending.
            // Never charge that user wait against the interpreter time budget.
            response = checkNotNull(files).handle(frame.op, frame.path, frame.data)
        }
        error("Python 执行超时（$seconds 秒），进程已关闭")
    }
}
