package com.alky.aide

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.android.apksig.ApkVerifier
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipFile

internal object PythonInstaller {
    val abi get() = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
    private const val limit = 16 * 1024 * 1024
    private fun archive(ctx: Context) = File(ctx.cacheDir, "python-installer/runtime.apk")
    fun clear(ctx: Context) { archive(ctx).delete() }

    @Suppress("DEPRECATION")
    private fun verify(ctx: Context, apk: File, expected: String) {
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, 0) ?: error("无效的 APK")
        check(info.packageName == CPython.pkg && info.versionName == expected &&
            CPython.isSupported(info.longVersionCode, info.versionName)) {
            "请选择 AIDE CPython ${CPython.version} 组件"
        }
        val signature = ApkVerifier.Builder(apk).build().verify()
        val ours = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners?.singleOrNull()?.toByteArray()
        check(ours != null && signature.isVerified &&
            signature.signerCertificates.singleOrNull()?.encoded?.contentEquals(ours) == true) {
            "组件签名与 AIDE 不一致"
        }
        ZipFile(apk).use { check(it.getEntry("lib/$abi/libaidepython.so") != null) { "请选择 $abi 版本" } }
    }

    @Synchronized fun prepare(ctx: Context, local: Uri?): Uri {
        val target = archive(ctx)
        val arch = checkNotNull(abi) { "当前架构不支持此组件" }
        target.parentFile!!.mkdirs()
        val tmp = File(target.parentFile, "incoming.apk")
        fun stage(input: InputStream? = null, url: String = "", expected: String = CPython.version) {
            tmp.outputStream().buffered().use { file ->
                val capped = object : OutputStream() {
                    var remaining = limit
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()))
                    override fun write(data: ByteArray, off: Int, len: Int) {
                        check(len <= remaining) { "组件文件过大" }
                        remaining -= len
                        file.write(data, off, len)
                    }
                }
                if (input != null) input.copyTo(capped)
                else ToolDownloads.download(url, "", 0L, capped) { _, _ -> }
            }
            verify(ctx, tmp, expected)
        }
        try {
            val stream = if (local != null) requireNotNull(ctx.contentResolver.openInputStream(local))
                else ctx.offlineExtension("python-${CPython.version}-$arch.apk")
            if (stream != null) {
                stream.use { stage(it) }
            } else {
                // New protocol versions may ship independently. A fresh install can use
                // the previous signed ABI while v3 propagates. Never downgrade or replace
                // an installed release with the same version, or relax local verification.
                val versions = if (CPython.installed(ctx)) listOf(CPython.version)
                    else listOf(CPython.version, "3.13.16-2")
                var failure: Exception? = null
                fetch@ for (version in versions) {
                    val origin = "https://github.com/ALKYH/AIDE/releases/download/python-$version/AIDE-Python-$arch.apk"
                    for (url in listOf(origin, "https://gh-proxy.com/$origin")) {
                        try {
                            stage(url=url, expected=version)
                            failure=null
                            break@fetch
                        } catch (e: java.util.concurrent.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failure=e
                        }
                    }
                }
                failure?.let { throw IllegalStateException("未获取到匹配的组件，请从文件安装。"+it.localizedMessage,it) }
            }
            check(tmp.renameTo(target)) { "无法暂存组件" }
            return FileProvider.getUriForFile(ctx, ctx.packageName + ".releases", target)
        } finally { tmp.delete() }
    }
}
