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
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object CPython {
    const val pkg = "com.alky.aide.python"
    const val version = "3.13.16-2"
    private val service by lazy { ComponentName(pkg, "$pkg.PythonService") }

    fun isCurrent(code: Long, name: String?) = code == 2L && name == version

    // Both releases speak the same Binder protocol. Only offer the current APK for installation.
    fun isSupported(code: Long, name: String?) =
        isCurrent(code, name) || (code == 1L && name == "3.13.16-1")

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

    suspend fun run(ctx: Context, request: ByteArray, wheels: List<ByteArray>): String {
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
                return exchange(local, request, wheels)
            }
        } finally {
            connection?.let { ctx.unbindService(it) }
        }
    }

    private suspend fun exchange(socket: ParcelFileDescriptor, request: ByteArray, wheels: List<ByteArray>) =
        suspendCancellableCoroutine<String> { cont ->
            // Interrupt blocked reads as well as writes on cancellation.
            cont.invokeOnCancellation {
                runCatching { Os.shutdown(socket.fileDescriptor, OsConstants.SHUT_RDWR) }
            }
            Dispatchers.IO.dispatch(cont.context) {
                try {
                    val out = DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(socket))
                    val input = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(socket))
                    out.writeInt(request.size)
                    out.write(request)
                    out.writeInt(wheels.size)
                    wheels.forEach { out.writeInt(it.size); out.write(it) }
                    out.flush()
                    val size = input.readInt()
                    check(size in 1..(800 * 1024)) { "CPython 回执过大" }
                    val data = ByteArray(size)
                    input.readFully(data)
                    cont.resume(data.decodeToString(throwOnInvalidSequence = true))
                } catch (e: Exception) {
                    cont.resumeWithException(IllegalStateException("CPython 进程中断或回执无效", e))
                }
            }
        }
}
