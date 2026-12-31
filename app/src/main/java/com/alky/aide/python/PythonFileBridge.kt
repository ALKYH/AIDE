package com.alky.aide

import com.alky.aide.engine.FileScope
import com.alky.aide.engine.WorkEntry

import kotlin.concurrent.write
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** One turn, one isolated process. File names and opcodes from the socket are untrusted.
 * The process only proposes changes. The parent publishes after script success, all
 * approvals, and a second version check under the shared checkout lock. */
internal class PythonFileBridge(
    private val fs: WorkspaceFiles,
    private val ws: Workspace,
    private val device: DeviceTurn?,
    private val scoped: Boolean,
    private val inputs: Map<String, ByteArray>,
    private val canRead: Boolean,
    private val canWrite: Boolean,
    private val guard: (String) -> Unit,
    private val changed: (String, String?) -> Unit,
    private val approve: suspend (String, JSONObject, String) -> Boolean,
    private val owner: CoroutineContext,
    private val target: (String) -> String,
    private val staged:Map<String,java.io.File> = emptyMap()
) {
    private val before = linkedMapOf<String, ByteArray>()
    private val metadata = mutableMapOf<String, WorkEntry?>()
    private val writes = linkedMapOf<String, ByteArray?>()
    private val directories = linkedMapOf<String, Boolean>()
    private var versionBytes = 0L
    private var outputBytes = 0L
    private var requests = 0
    private var enumerated = 0
    private val base = device?.base.orEmpty()

    fun configure(request: JSONObject) {
        if (!scoped) return
        request.put("projectAlias", device == null)
        request.put("outputAlias", device == null || base.isNotEmpty())
        when {
            device == null -> request.put("homeAlias", "/work/.aide/home")
            base == "home" -> request.put("homeAlias", "/work")
        }
    }

    private fun row(entry: WorkEntry) = JSONArray()
        .put(entry.directory).put(entry.size).put(entry.modified)

    private fun attachment(op: Int, path: String): ByteArray {
        val name = path.removePrefix("/input").removePrefix("/")
        val bytes = inputs[name]
        val local=staged[name]
        fun meta(size:Long) = JSONArray().put(false).put(size).put(0)
        return when (op) {
            1 -> ((bytes?.size?.toLong() ?: local?.length())?.let(::meta)?.toString() ?: "null").toByteArray()
            2 -> {
                require(name.isEmpty())
                JSONObject().also { out ->
                    inputs.forEach { (n,b) -> out.put(n,meta(b.size.toLong())) }
                    staged.forEach { (n,b) -> out.put(n,meta(b.length())) }
                }.toString().toByteArray()
            }
            3 -> bytes ?: checkNotNull(local).also {
                require(it.length() in 1..localPythonLimit){"附件超出 Python 读取上限"}
            }.readBytes()
            else -> error("附件仅提供临时副本")
        }
    }

    suspend fun source(path: String, limit: Int = 32 shl 20): ByteArray {
        before[path]?.let { return it }
        check(canRead && (device == null || device.allows(path))) { "文件不在读取授权范围内" }
        withContext(owner) {
            guard(path)
            check(approve("read_file", JSONObject().put("path",path), "Python 读取 · $path")) { "未获准读取 $path" }
            guard(path)
        }
        require(before.size < 1024) { "本次读取的文件过多" }
        if (path in metadata) check(fs.stat(path) == metadata[path]) { "文件在读取前已变化 · $path" }
        val remaining = (32L shl 20) - versionBytes
        val bytes = checkNotNull(fs.read(path, minOf(limit, remaining.toInt()))) { "源文件已不存在 · $path" }
        versionBytes += bytes.size
        before[path] = bytes
        return bytes
    }

    private fun remember(entry: WorkEntry?, path: String) {
        if (metadata.containsKey(path)) check(metadata[path] == entry) { "文件已变化 · $path" }
        else metadata[path] = entry
    }

    suspend fun handle(op: Int, guest: String, data: ByteArray): ByteArray {
        currentCoroutineContext().ensureActive()
        require(++requests <= 32768) { "本次文件请求过多" }
        if (guest == "/input" || guest.startsWith("/input/")) return attachment(op,guest)
        require(scoped && (guest == "/work" || guest.startsWith("/work/"))) { "没有工作目录授权" }
        val name = guest.removePrefix("/work").removePrefix("/")
        FileScope.validate(name, op == 2)
        val path = if (name.isEmpty()) base else target(name)
        FileScope.validate(path, op == 2)
        if (op < 4 && !canRead) {
            if (op == 1) return "null".toByteArray()
            error("当前不可读取项目文件")
        }
        return when (op) {
            1 -> {
                withContext(owner) { guard(path) }
                val entry = fs.stat(path)
                remember(entry, path)
                (entry?.let(::row)?.toString() ?: "null").toByteArray()
            }
            2 -> {
                withContext(owner) {
                    guard(path)
                    check(approve("list_files", JSONObject(), "Python 列出目录 · "+path.ifEmpty { "." })) { "未获准列出目录" }
                    guard(path)
                }
                val list = fs.list(path)
                enumerated += list.size
                require(enumerated <= 32768) { "请缩小遍历范围" }
                val json = JSONObject()
                for (entry in list) {
                    remember(entry,entry.path)
                    json.put(entry.path.substringAfterLast('/'),row(entry))
                }
                json.toString().toByteArray().also { require(it.size <= 8 shl 20) }
            }
            3 -> {
                check(metadata[path]?.directory == false) { "请先打开普通文件" }
                source(path)
            }
            4, 5 -> {
                if (metadata[path]?.directory == false && path !in before) {
                    source(path)
                }
                propose(path, if (op == 4) data else null)
                ByteArray(0)
            }
            6, 7 -> {
                writable(path)
                check(directories.put(path, op == 6) == null && path !in writes) { "目录变更重复" }
                ByteArray(0)
            }
            else -> error("未知文件操作")
        }
    }

    private fun writable(path: String) {
        check(scoped && canWrite && (device == null || device.allows(path))) { "文件不在写入范围内 · $path" }
        FileScope.validate(path)
        require(writes.size + directories.size < 256) { "单次变更最多 256 项" }
    }

    fun propose(path: String, data: ByteArray?) {
        if (data != null && data.contentEquals(before[path])) return
        writable(path)
        require(data != null || path in before) { "无法删除未读取的文件" }
        check(path !in writes && path !in directories) { "输出路径重复" }
        if (device != null) require((data?.size ?: 0) <= deviceFileLimit) { "全局文件不能超过 8 MiB · $path" }
        outputBytes += data?.size ?: 0
        require(outputBytes <= 32L shl 20) { "本次输出超过 32 MiB" }
        writes[path] = data
    }

    private suspend fun review(path: String, description: String, value: String = "") {
        guard(path)
        val args = JSONObject().put("path",path).put("content",value)
        check(approve("write_file",args,description)) { "未获准写入 $path，未保存本次输出" }
    }

    // The interpreter creates empty mount points for aliases that do not
    // exist on the host. Materialize a missing parent only if the script
    // wrote a child. It gets the same approval, CAS, journal and rollback as
    // an explicit mkdir. A project may be missing both .aide and .aide/home.
    private fun prepareAliases() {
        val roots = when {
            device == null -> listOf("output", ".aide", ".aide/home")
            base.isNotEmpty() -> listOf("$base/output")
            else -> return
        }
        for (path in roots) {
            if (path in directories || path in writes) continue
            val parent = path.substringBeforeLast('/', "")
            if (!(path in metadata && metadata[path] == null || directories[parent] == true)) continue
            if (writes.none { (name, data) -> data != null && name.startsWith("$path/") } &&
                directories.none { (name, create) -> create && name.startsWith("$path/") }) continue
            writable(path)
            directories[path] = true
        }
    }

    suspend fun publish(answer: String, verifiedRead:(String)->Unit={}): String {
        if (writes.isEmpty() && directories.isEmpty()) {
            before.keys.forEach(verifiedRead)
            return answer
        }
        prepareAliases()
        // The legacy channel reports file destinations without explicit mkdir events.
        // Include every missing project parent in review, publication and compensation.
        if(device==null)withContext(Dispatchers.IO){
            for((path,data) in writes)if(data!=null){
                var parent=path.substringBeforeLast('/',"")
                while(parent.isNotBlank() && parent !in directories && fs.stat(parent)==null){
                    writable(parent)
                    check(parent !in writes){"输出文件和目录冲突"}
                    directories[parent]=true
                    parent=parent.substringBeforeLast('/',"")
                }
            }
        }
        val ordered = directories.entries.sortedBy { entry -> entry.key.count { it == '/' } }
        val text = mutableMapOf<String,String?>()
        for ((path,create) in ordered) review(path, (if (create) "新建目录 · " else "删除空目录 · ") + path)
        for ((path,data) in writes) {
            val old = before[path]
            val (preview,value) = withContext(Dispatchers.Default) {
                val value = data?.takeIf { it.size <= 2 shl 20 }?.pythonText()
                val preview = when {
                    data == null -> "删除文件 · $path · "+checkNotNull(old).size+" B"
                    value != null && value.length <= 32768 && (old?.size ?: 0) <= 32768 &&
                        (old == null || old.pythonText() != null) -> reviewChange(path,old?.pythonText(),value)
                    else -> (if (old == null) "新建文件 · " else "替换文件 · ") + path + " · " + data.size + " B"
                }
                preview to value
            }
            text[path] = value
            review(path,preview,value?.take(32768).orEmpty())
        }
        val paths = before.keys + writes.keys + directories.keys
        paths.forEach(guard)
        withContext(Dispatchers.IO) {
            ws.checkoutLock.write {
                for (path in before.keys + writes.keys) {
                    ensureActive()
                    val old = before[path]
                    check(if (old == null) fs.stat(path) == null else old.contentEquals(fs.read(path))) {
                        "文件已被其他操作修改 · $path"
                    }
                }
                for ((path,create) in directories) {
                    val existing = fs.stat(path)
                    check(if (create) existing == null else existing?.directory == true) { "目录已变化 · $path" }
                }
                fs.publishBatch {
                    val undo = mutableListOf<() -> Unit>()
                    fun applyChange(save: () -> Unit, revert: () -> Unit) {
                        if (device != null) device.publishWithUndo(undo,save) else {
                            save()
                            undo.add(revert)
                        }
                    }
                    try {
                        for ((path,create) in ordered) if (create) {
                            ensureActive()
                            applyChange({ fs.mkdir(path) }, { fs.rmdir(path) })
                        }
                        // Create destinations before removing sources on moves.
                        for ((path,data) in writes.entries.sortedBy { it.value == null }) {
                            ensureActive()
                            val old = before[path]
                            applyChange({ fs.commit(path,old,data) }, { fs.commit(path,data,old) })
                        }
                        for ((path,create) in ordered.asReversed()) if (!create) {
                            ensureActive()
                            applyChange({ fs.rmdir(path) }, { fs.mkdir(path) })
                        }
                    } catch (failure: Exception) {
                        for (rollback in undo.asReversed()) runCatching { rollback() }.onFailure(failure::addSuppressed)
                        if (failure.suppressed.isNotEmpty() && failure !is CancellationException)
                            throw IllegalStateException("有文件在回滚时再次发生变化，请检查工作区",failure)
                        throw failure
                    }
                }
            }
        }
        writes.keys.forEach { changed(it, text[it]) }
        directories.keys.forEach { changed(it, null) }
        // Only publish reads once this execution and every checked write have
        // succeeded. An attachment, listing, attempted open or printed path is not evidence.
        for(path in before.keys)if(path !in writes)verifiedRead(path)
        return answer+"\n已写入 "+(writes.keys+directories.keys).joinToString("、")
    }
}
