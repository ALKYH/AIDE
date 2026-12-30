package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** The only host paths used by a guest are generated here from AIDE project IDs.
 * Guest paths are records inside a single snapshot and never become host filenames. */
internal class PythonFiles(private val directory: File, project: String) {
    private val snapshot = File(directory, (if (project == "default") project else UUID.fromString(project).toString()) + ".gz")
    private val variables = File(directory, snapshot.nameWithoutExtension + ".env")
    private val modules = File(directory, snapshot.nameWithoutExtension + ".modules")
    private val registry = File(directory, snapshot.nameWithoutExtension + ".tools")
    private val pending = File(directory, ".pending")

    fun usedBytes() = directory.listFiles()?.sumOf { it.length() } ?: 0L
    fun projectBytes() = snapshot.length() + variables.length() + modules.length() + registry.length()

    fun environmentText(): String {
        if (!variables.exists()) return ""
        check(variables.length() <= 4096)
        return variables.readText()
    }

    fun setEnvironment(text: String) {
        parseEnvironment(text)
        if (text.isBlank()) Files.deleteIfExists(variables.toPath())
        else commit(variables, text.toByteArray())
    }

    private fun unpack(file:File):String {
        check(file.length() <= MAX_RECORD) { "Python 快照过大" }
        val json = ByteArrayOutputStream()
        GZIPInputStream(file.inputStream()).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                check(json.size() + n <= MAX_RECORD) { "Python 快照解压后过大" }
                json.write(buffer, 0, n)
            }
        }
        return json.toString("UTF-8")
    }

    fun read(): JSONArray = if(snapshot.isFile)validated(JSONArray(unpack(snapshot)),MAX_QUOTA) else JSONArray()

    fun libraries():Map<String,String>{
        if(!modules.isFile)return emptyMap()
        val data=JSONObject(unpack(modules))
        return PythonModules.validate(data.keys().asSequence().associateWith {data.getString(it)})
    }

    fun tools(): List<PythonAction> {
        if (!registry.isFile) return emptyList()
        val items = JSONArray(unpack(registry))
        return List(items.length()) { PythonAction.parse(items.getJSONObject(it)) }
    }

    fun versions():List<ToolVersions> {
        if(!registry.isFile)return emptyList()
        val rows=JSONArray(unpack(registry))
        return List(rows.length()){ToolVersions.decode(rows.getJSONObject(it))}
    }

    fun packageFor(action:PythonAction):PythonToolPackage {
        // A call needs the live grant, never Python source from earlier revisions.
        if(registry.isFile){
            val rows=JSONArray(unpack(registry))
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                if(row.getString("name")==action.name && PythonAction.parse(row)==action)
                    return PythonToolPackage.decode(row)
            }
        }
        error("工具已更新或移除，请重新加载")
    }

    /** A single atomic commit publishes code, permissions, metadata and revision history.
     * All callers run under AgentPython.storage. Existing assistant edits preserve scopes. */
    private fun publish(rows:List<ToolVersions>,name:String,item:ToolVersions?){
        val changed=(rows.filterNot {it.current.action.name==name}+listOfNotNull(item)).sortedBy {it.current.action.name}
        check(changed.size<=32){"每个项目最多注册 32 个工具"}
        if(changed.isEmpty())Files.deleteIfExists(registry.toPath())
        else {
            val payload=JSONArray(changed.map {it.encode()}).toString().toByteArray()
            check(payload.size<=MAX_RECORD){"工具与版本记录超过 640 KiB，请先导出并清理不再使用的历史版本"}
            pack(registry,payload)
        }
    }

    fun installPackage(old:ToolVersions?,next:PythonToolPackage){
        val name=next.action.name
        val rows=versions()
        val live=rows.find {it.current.action.name==name}
        check(old==live){"工具已变更，请重新审阅"}
        check(old==null || next.newerThan(old.current)){"请导入比当前版本更新的工具"}
        val current=next.copy(action=next.action.copy(enabled=old?.current?.action?.enabled ?: true))
        val history=if(old==null)emptyList() else (listOf(old.current)+old.history).take(3)
        publish(rows,name,ToolVersions(current,history))
    }

    fun clearVersions(expected:ToolVersions){
        val rows=versions()
        check(expected in rows){"工具已变更，请重新加载"}
        publish(rows,expected.current.action.name,ToolVersions(expected.current))
    }

    fun replace(old:PythonAction?,next:PythonAction?){
        val name=requireNotNull(old ?: next).name
        val rows=versions()
        val live=rows.find {it.current.action.name==name}
        check(live?.current?.action==old && (next==null || next.name==name)){"工具已变更，请刷新后再试"}
        val updated=when{
            next==null->null
            live==null->ToolVersions(PythonToolPackage(next))
            live.current.action.copy(enabled=next.enabled)==next->live.copy(current=live.current.copy(action=next))
            else->{
                val oldItem=live.current
                val item=oldItem.copy(action=next,version=oldItem.nextVersion())
                ToolVersions(item,(listOf(oldItem)+live.history).take(3))
            }
        }
        publish(rows,name,updated)
    }

    fun install(added:Map<String,String>){
        val merged=PythonModules.merge(libraries(),added)
        pack(modules,JSONObject(merged).toString().toByteArray())
    }

    fun remove(name:String){
        val next=PythonModules.without(libraries(),name)
        if(next.isEmpty()) Files.deleteIfExists(modules.toPath())
        else pack(modules,JSONObject(next).toString().toByteArray())
    }

    fun write(files: JSONArray, quota: Int) {
        val clean = validated(files, quota)
        if (clean.length() == 0 || (clean.length() == 1 && clean.getJSONObject(0).let {
                it.getString("p") == "lib" && !it.has("b")
            })) {
            Files.deleteIfExists(snapshot.toPath())
            return
        }
        pack(snapshot,clean.toString().toByteArray())
    }

    private fun pack(file:File,bytes:ByteArray){
        check(bytes.size <= MAX_RECORD)
        val packed = ByteArrayOutputStream()
        GZIPOutputStream(packed).use { it.write(bytes) }
        commit(file, packed.toByteArray())
    }

    private fun commit(target: File, bytes: ByteArray) {
        check(bytes.size <= MAX_RECORD)
        if (target.isFile && target.length() == bytes.size.toLong() && target.readBytes().contentEquals(bytes)) return
        check(directory.isDirectory || directory.mkdirs()) { "无法创建 Python 存储" }
        // A new transaction can reclaim a staging file left by a killed process.
        Files.deleteIfExists(pending.toPath())
        check(projectBytes() > 0 || directory.listFiles().orEmpty().map { it.nameWithoutExtension }.distinct().size < 32) { "最多保存 32 个项目环境，请先清理旧环境" }
        check(usedBytes() - target.length() + bytes.size <= TOTAL_BYTES) { "Python 总存储已满，请清理旧环境" }
        try {
            FileOutputStream(pending).use { it.write(bytes); it.fd.sync() }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(pending.toPath())
        }
    }

    fun clear(all: Boolean) {
        if (all) directory.listFiles()?.forEach { Files.deleteIfExists(it.toPath()) }
        else {
            Files.deleteIfExists(snapshot.toPath())
            Files.deleteIfExists(variables.toPath())
            Files.deleteIfExists(modules.toPath())
            Files.deleteIfExists(registry.toPath())
            Files.deleteIfExists(pending.toPath())
        }
    }

    companion object {
        const val MAX_QUOTA = 256 * 1024
        const val TOTAL_BYTES = 4 * 1024 * 1024
        const val MAX_RECORD = 640 * 1024
        private val hex = Regex("[0-9a-f]*")

        fun parseEnvironment(text: String): JSONObject {
            require(text.toByteArray().size <= 4096) { "环境变量最多 4 KiB" }
            val values = JSONObject()
            for (line in text.lineSequence().filter { it.isNotBlank() }) {
                val name = line.substringBefore('=').trim()
                require('=' in line && Regex("[A-Za-z_][A-Za-z0-9_]{0,63}").matches(name) &&
                    name !in setOf("HOME","TMPDIR","PYTHONPATH") && !values.has(name) && values.length() < 24) {
                    "每行填写一个有效且唯一的 NAME=value，最多 24 项。HOME、TMPDIR、PYTHONPATH 由沙箱管理。"
                }
                values.put(name, line.substringAfter('='))
            }
            return values
        }

        fun validated(files: JSONArray, quota: Int): JSONArray {
            require(quota in 1..MAX_QUOTA && files.length() <= 128) { "虚拟文件配额或条目数超限" }
            val dirs = mutableSetOf("")
            val seen = mutableSetOf<String>()
            val clean = JSONArray()
            var bytes = 0
            for (index in 0 until files.length()) {
                val entry = files.getJSONObject(index)
                val path = entry.get("p") as? String ?: error("无效的虚拟路径")
                val parts = path.split('/')
                require(path.length <= 192 && parts.size <= 12 && parts.none {
                    it.isEmpty() || it == "." || it == ".." || it.any { c -> c.isISOControl() || c == '\\' }
                } && path.substringBeforeLast('/', "") in dirs && seen.add(path)) { "无效或重复的虚拟路径" }
                val result = JSONObject().put("p", path)
                if (entry.has("b")) {
                    val data = entry.get("b") as? String ?: error("虚拟文件格式无效")
                    require(data.length <= (quota - bytes) * 2 && data.length % 2 == 0 && hex.matches(data)) {
                        "虚拟文件无效或超过项目配额"
                    }
                    bytes += data.length / 2
                    result.put("b", data)
                } else dirs.add(path)
                clean.put(result)
            }
            return clean
        }
    }
}
