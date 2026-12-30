package com.alky.aide

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import com.sun.jna.NativeLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection

/** Only the native library is optional. Both archives contain the same pinned ELF. */
internal object VoskRuntime {
    private const val version = "0.3.75"
    private data class Binary(val size: Long, val digest: String)
    private val binaries = mapOf(
        "arm64-v8a" to Binary(10042800, "06965ebb4e5eb3a9e4a815755e178d9553392e3fe8d3d368ac46952ad3694173"),
        "armeabi-v7a" to Binary(8985628, "a89defe2b093be392c793fd9fe21c65dd0a86818de9e42eef51b76db92549181"),
        "x86" to Binary(10397552, "ecc56ef0a441f2bab6ff34401f4b6935576fd58e9f41d207026efabd748b3982"),
        "x86_64" to Binary(10335120, "139c42691fae9f5a65c390c0a1311fac1fc9119be662469f32e1af6cefbe496f")
    )
    private val abi = (if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS)
        .firstOrNull { it in binaries }
    val archive get() = "vosk-$version-$abi.zip"
    private fun library(ctx: Context) = File(ctx.noBackupFilesDir, "speech/runtime/$version/$abi/libvosk.so")
    fun installed(ctx: Context): Boolean {
        val spec = binaries[abi] ?: return false
        return library(ctx).length() == spec.size
    }

    private fun verified(file: File, spec: Binary): Boolean {
        if (file.length() != spec.size) return false
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val data = ByteArray(65536)
            while (true) {
                val n = input.read(data)
                if (n < 0) break
                hash.update(data, 0, n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) } == spec.digest
    }

    // Only invoked from IO threads immediately before Model(), never at app startup.
    @Volatile private var loaded: NativeLibrary? = null
    @Synchronized fun load(ctx: Context) {
        if (loaded != null) return
        val file = library(ctx)
        val spec = binaries.getValue(checkNotNull(abi))
        if (!verified(file, spec)) {
            file.delete()
            error(ctx.getString(R.string.speech_runtime_invalid))
        }
        NativeLibrary.addSearchPath("vosk", file.parent!!)
        loaded = NativeLibrary.getInstance(file.absolutePath).also { it.getFunction("vosk_model_new") }
    }

    suspend fun ensure(ctx: Context, offline: Uri? = null) {
        val spec = binaries[abi] ?: error(ctx.getString(R.string.speech_runtime_invalid))
        val file = library(ctx)
        if (offline == null && verified(file, spec)) return
        val dir = file.parentFile!!
        check(dir.isDirectory || dir.mkdirs())
        val zip = File(dir, "archive.part")
        val stage = File(dir, "engine.part")
        val invalid = ctx.getString(R.string.speech_runtime_invalid)
        suspend fun copy(input: InputStream, target: File, limit: Long) {
            target.outputStream().buffered().use { output ->
                var size = 0L
                val buffer = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    check(size <= limit) { invalid }
                    output.write(buffer, 0, n)
                }
            }
        }
        suspend fun extract() {
            stage.delete()
            ZipFile(zip).use { source ->
                val entry = source.getEntry("jni/$abi/libvosk.so") ?: error(invalid)
                check(entry.size == spec.size) { invalid }
                source.getInputStream(entry).use { copy(it, stage, spec.size) }
            }
            check(verified(stage, spec) && stage.setReadOnly()) { invalid }
            currentCoroutineContext().ensureActive()
            android.system.Os.rename(stage.path, file.path)
        }
        try {
            if (offline != null) {
                checkNotNull(ctx.contentResolver.openInputStream(offline)) { invalid }.use { copy(it, zip, 16_777_216) }
                extract()
                return
            }
            ctx.offlineExtension(archive)?.use {
                copy(it, zip, 16_777_216)
                extract()
                return
            }
            val urls = listOf(
                "https://github.com/ALKYH/AIDE/releases/download/v3.5.1/$archive",
                "https://repo.maven.apache.org/maven2/com/alphacephei/vosk-android/$version/vosk-android-$version.aar"
            )
            for (url in urls) {
                currentCoroutineContext().ensureActive()
                val connection = URL(url).openConnection() as HttpsURLConnection
                try {
                    connection.connectTimeout = 8000
                    connection.readTimeout = 15000
                    check(connection.responseCode == 200)
                    connection.inputStream.use { copy(it, zip, 16_777_216) }
                    extract()
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                } finally {
                    connection.disconnect()
                }
            }
            error(ctx.getString(R.string.speech_runtime_failed))
        } finally {
            zip.delete()
            stage.delete()
        }
    }
}
