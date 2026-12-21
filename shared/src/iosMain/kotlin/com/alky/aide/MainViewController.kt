package com.alky.aide

import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.serialization.json.Json
import platform.Foundation.NSUserDefaults
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.UIKit.UIViewController

fun MainViewController(documents: String, initialPage: String, widgets: AppleWidgets, fixtureToken: String): UIViewController {
    val files = AppleProjectFiles(documents.toPath() / "AIDE")
    val support = requireNotNull(documents.toPath().parent) / "Library" / "Application Support" / "AIDE"
    val archive = AppleArchive(support)
    val defaults = NSUserDefaults.standardUserDefaults
    val key = "aide.display.v1"
    val preferences = defaults.stringForKey(key)?.let {
        runCatching { Json.decodeFromString<MobilePreferences>(it) }.getOrNull()
    } ?: MobilePreferences()
    val surfaces = AppleSurfaces(widgets)
    val services = MobileServices(AppleModelHttp, object : SecretStore {
        override fun read(slot: String, endpoint: String) = widgets.readSecret(slot, endpoint)
        override fun save(slot: String, endpoint: String, secret: String) = widgets.saveSecret(slot, endpoint, secret)
    })
    val fixture = if (fixtureToken.isNotEmpty() && initialPage == "Terminal")
        appleRemote("http://127.0.0.1:18765", fixtureToken) else null
    return ComposeUIViewController {
        androidx.compose.runtime.CompositionLocalProvider(LocalMobileSurfaces provides surfaces, LocalServices provides services) {
            MobileWorkbench(files, archive, ::appleRemote, initialPage, preferences, fixture) {
                defaults.setObject(Json.encodeToString(MobilePreferences.serializer(), it), forKey = key)
            }
        }
    }
}

internal class AppleProjectFiles(private val root: Path) : ProjectFiles {
    private val fs = FileSystem.SYSTEM

    private fun checkRoot() {
        fs.createDirectories(root)
        val info = fs.metadata(root)
        check(info.isDirectory && info.symlinkTarget == null) { "工作区目录无效" }
    }

    override suspend fun list(): List<String> {
        checkRoot()
        return fs.list(root).filter { path ->
            validFilename(path.name) && fs.metadataOrNull(path)?.let {
                it.isRegularFile && it.symlinkTarget == null
            } == true
        }.map { it.name }.sorted()
    }

    override suspend fun read(name: String): String {
        require(validFilename(name))
        checkRoot()
        val path = root / name
        val info = fs.metadata(path)
        require(info.isRegularFile && info.symlinkTarget == null && (info.size ?: 0) <= maxFileBytes) {
            "仅支持 256 KiB 以内的文本文件"
        }
        return fs.read(path) {
            readByteArray().decodeToString(throwOnInvalidSequence = true)
        }.also { require('\u0000' !in it) { "无法编辑二进制文件" } }
    }

    override suspend fun removeCreated(edit: FileEdit) {
        require(edit.created)
        check(read(edit.path) == edit.after) { "文件已修改，无法撤销创建" }
        fs.delete(root / edit.path, mustExist = true)
    }

    override suspend fun save(name: String, text: String, previous: String?) {
        require(validFilename(name))
        checkRoot()
        val path = root / name
        val bytes = text.encodeToByteArray()
        require(bytes.size <= maxFileBytes) { "文件超过 256 KiB，未保存" }
        if (previous == null) {
            fs.write(path, mustCreate = true) { write(bytes) }
            return
        }
        val staging = root / ".save-${kotlin.random.Random.nextLong()}"
        try {
            fs.write(staging, mustCreate = true) { write(bytes) }
            check(read(name) == previous) { "磁盘内容已变化，请新建文件保存副本" }
            fs.atomicMove(staging, path)
        } finally {
            fs.delete(staging, mustExist = false)
        }
    }
}
