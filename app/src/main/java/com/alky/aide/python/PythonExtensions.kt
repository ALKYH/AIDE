package com.alky.aide

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class PythonWheel(val name: String, val version: String, val size: Long, val sha: String, val url: String) {
    fun verify(bytes: ByteArray): ByteArray {
        check(bytes.size.toLong() == size && MessageDigest.getInstance("SHA-256").digest(bytes).toHexString() == sha) {
            "$name 校验失败，请重新安装"
        }
        return bytes
    }
}

internal data class PythonBundle(val title: String, val wheels: List<PythonWheel>) {
    val id get() = wheels.first().name
    val size get() = wheels.sumOf { it.size }
    val description get() = wheels.joinToString(" · ") { it.name + " " + it.version }
}

/** Device-wide, immutable wheel cache. Only accept exact catalog files, never run pip on the host. */
internal class PythonExtensions(private val ctx: Context) {
    private val root = File(ctx.noBackupFilesDir, "python-wheels")
    val catalog by lazy {
        val data = JSONArray(ctx.assets.open("python/wheels.json").bufferedReader().use { it.readText() })
        List(data.length()) { i ->
            val row = data.getJSONObject(i)
            val parts = row.getJSONArray("wheels")
            PythonBundle(row.getString("title"), List(parts.length()) { j ->
                val w = parts.getJSONObject(j)
                PythonWheel(w.getString("name"), w.getString("version"), w.getLong("size"),
                    w.getString("sha256"), w.getString("url"))
            })
        }
    }
    private fun directory(bundle: PythonBundle) = File(root, bundle.id)
    fun installed(bundle: PythonBundle) = bundle.wheels.all { File(directory(bundle), it.sha).length() == it.size }
    fun present(bundle: PythonBundle) = directory(bundle).isDirectory
    fun enabled(bundle: PythonBundle) = installed(bundle) && !File(directory(bundle), "disabled").exists()
    fun toggle(bundle: PythonBundle, on: Boolean) = synchronized(lock) {
        check(installed(bundle))
        val marker = File(directory(bundle), "disabled")
        if (on) Files.deleteIfExists(marker.toPath()) else marker.createNewFile()
    }
    fun remove(bundle: PythonBundle) = synchronized(lock) { check(directory(bundle).deleteRecursively()) }

    fun install(bundle: PythonBundle, fetch: (PythonWheel) -> ByteArray = { w ->
        val out = java.io.ByteArrayOutputStream()
        ToolDownloads.download(w.url, w.sha, w.size, out) { _, _ -> }
        out.toByteArray()
    }) {
        val payloads = bundle.wheels.associateWith { it.verify(fetch(it)) }
        synchronized(lock) {
            val dir = directory(bundle)
            check(dir.isDirectory || dir.mkdirs())
            val tmp = File(dir, ".incoming")
            try {
                payloads.forEach { (w, bytes) ->
                    tmp.writeBytes(bytes)
                    Files.move(tmp.toPath(), File(dir, w.sha).toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING)
                }
                dir.listFiles()?.filter { f -> f.name != "disabled" && payloads.keys.none { it.sha == f.name } }
                    ?.forEach { it.delete() }
            } finally { tmp.delete() }
        }
    }
    fun active() = synchronized(lock) {
        catalog.filter(::enabled).flatMap { bundle ->
            bundle.wheels.map { it.verify(File(directory(bundle), it.sha).readBytes()) }
        }
    }
    private companion object { val lock = Any() }
}
