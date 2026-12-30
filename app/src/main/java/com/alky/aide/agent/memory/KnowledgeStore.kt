package com.alky.aide

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class UserSkill(
    val name: String, val description: String, val body: String, val enabled: Boolean = true
)

internal data class MemoryNote(val key: String, val text: String, val enabled: Boolean = true)

internal data class KnowledgeState(
    val skillsEnabled: Boolean = true,
    val skillMaintenance: Boolean = true,
    val memoryEnabled: Boolean = false,
    val autoMemory: Boolean = true,
    val skills: List<UserSkill> = emptyList(),
    val memories: List<MemoryNote> = emptyList(),
    val skillRevision: Long = 0,
    val memoryRevision: Long = 0
)

private val reservedNames by lazy {
    studioSkills.map { it.command.removePrefix("/") }.toSet() +
        setOf("help", "compact", "plan", "review", "device", "clarify", "phone-use", "skydive", "status", "scheme")
}
private val skillName = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
private val credential = Regex(
    """(?i)(?:password|token|secret|api[_ -]?key|密码|密钥|令牌|验证码)["']?\s*(?:[:=：]|是|为)\s*\S+|://[^/\s:]+:[^/\s]+@"""
)

private fun checkContent(value: String) {
    require(value.none { it.isISOControl() && it !in "\n\r\t" }) { "内容中包含不可用的控制字符" }
    require(safeContext(value) && !credential.containsMatchIn(value)) { "内容疑似含有密码、密钥或令牌，请移除后保存" }
}

private fun UserSkill.validate() {
    require(name.length in 1..64 && skillName.matches(name)) { "技能名请用 1–64 位小写字母和数字，词间可用单个连字符" }
    require(name !in reservedNames) { "技能名与内置命令冲突" }
    require(description.length <= 1024 && description.isNotBlank()) { "技能描述需为 1–1024 字" }
    require(body.length <= 24000 && body.isNotBlank()) { "技能正文需为 1–24000 字" }
    checkContent(description)
    checkContent(body)
}

internal fun validateSkills(skills: List<UserSkill>) {
    require(skills.size <= 32) { "最多保存 32 个技能" }
    skills.forEach { it.validate() }
    require(skills.distinctBy { it.name }.size == skills.size) { "已有同名技能" }
}

internal fun validateMemories(memories: List<MemoryNote>) {
    require(memories.size <= 64) { "最多保存 64 条记忆" }
    for (note in memories) {
        require(note.key.length in 1..64 && note.key == note.key.trim() && note.key.none { it.isISOControl() }) {
            "记忆名称需为 1–64 字的单行文字"
        }
        require(note.text.length <= 600 && note.text.isNotBlank()) { "每条记忆内容需为 1–600 字" }
        checkContent(note.key + ": " + note.text)
    }
    require(memories.distinctBy { it.key.lowercase() }.size == memories.size) { "已有同名记忆" }
    require(memories.sumOf { it.key.length + it.text.length } <= 8000) { "记忆名称和内容合计不能超过 8000 字" }
}

// Only consume the two descriptive fields. Other front matter, including allowed-tools,
// cannot grant permissions, trigger scripts or reference arbitrary files on the device.
internal fun parseSkillMarkdown(raw: String): UserSkill {
    require(raw.length <= 131072 && raw.toByteArray().size <= 131072) { "SKILL.md 不能超过 128 KiB" }
    val lines = raw.removePrefix("\uFEFF").lines()
    require(lines.first().trimEnd() == "---") { "SKILL.md 首行应为 ---" }
    val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" }
        ?: throw IllegalArgumentException("SKILL.md 文件头缺少结束标记 ---")
    val fields = mutableMapOf<String, String>()
    var index = 1
    while (index < end) {
        val line = lines[index++]
        val field = line.substringBefore(':', "").trimEnd()
        if (field != "name" && field != "description") continue
        require(field !in fields) { "SKILL.md 中的 $field 重复" }
        val value = line.substringAfter(':').trim()
        val continuation = mutableListOf<String>()
        while (index < end && (lines[index].isBlank() || lines[index].startsWith(' '))) {
            continuation.add(lines[index++])
        }
        val first = value.substringBefore(" #").trimEnd()
        fields[field] = when {
            first in setOf(">", ">-", ">+", "|", "|-", "|+") ->
                continuation.joinToString(if (first.startsWith('|')) "\n" else " ") { it.trim() }.trim()
            value.startsWith('"') -> {
                try {
                    val reader = JSONTokener(value.drop(1))
                    reader.nextString('"').also { require(reader.nextClean() in "\u0000#") }
                } catch (_: Exception) { throw IllegalArgumentException("SKILL.md 的 $field 引号或转义有误") }
            }
            value.startsWith('\'') -> {
                val last = value.lastIndexOf('\'')
                require(last > 0) { "SKILL.md 的 $field 引号未闭合" }
                value.substring(1, last).replace("''", "'")
            }
            else -> (listOf(first) + continuation).joinToString(" ") { it.trim() }.trim()
        }
    }
    val name = requireNotNull(fields["name"]) { "SKILL.md 文件头缺少 name" }
    val description = requireNotNull(fields["description"]) { "SKILL.md 文件头缺少 description" }
    val body = lines.subList(end + 1, lines.size).joinToString("\n").trim('\n')
    return UserSkill(name, description, body).also { it.validate() }
}

internal fun UserSkill.toSkillMarkdown(): String {
    validate()
    return "---\nname: $name\ndescription: " + JSONObject.quote(description) + "\n---\n\n$body\n"
}

internal data class LibraryState<T>(
    val enabled: Boolean,
    val automatic: Boolean = true,
    val entries: List<T> = emptyList(),
    val revision: Long = 0
)

// Data, settings, write locks and optimistic revisions are independent. Only a model
// request needs a read-only projection of both libraries.
internal class LocalLibrary<T>(
    private val label: String,
    private val fileName: String,
    private val initial: LibraryState<T>,
    private val validate: (List<T>) -> Unit,
    private val encode: (T) -> JSONObject,
    private val decode: (JSONObject) -> T
) {
    private val gate = Mutex()
    private val content = MutableStateFlow(initial.copy(enabled=false, revision=-1))
    val state = content.asStateFlow()
    private var file: File? = null

    private fun parse(json: JSONObject, enabled: String, automatic: String, entries: String): LibraryState<T> {
        require(json.getInt("version") == 1)
        val items = json.getJSONArray(entries)
        val revision = json.getLong("revision")
        require(revision >= 0)
        return LibraryState(json.getBoolean(enabled),json.getBoolean(automatic),
            List(items.length()) { decode(items.getJSONObject(it)) }.also(validate),revision)
    }

    internal fun open(directory: File, legacy: File, enabled: String, automatic: String, entries: String) {
        try {
            val target = File(directory,fileName)
            File(directory,"$fileName.tmp").delete()
            val loaded = when {
                target.exists() -> parse(target.json(),"enabled","automatic","entries")
                legacy.exists() -> parse(legacy.json(),enabled,automatic,entries).also { persist(target,it) }
                else -> initial
            }
            file = target
            content.value = loaded
        } catch (_: Exception) { unavailable() }
    }

    internal fun unavailable() { content.value = initial.copy(enabled=false,revision=-2) }

    private fun File.json(): JSONObject {
        require(length() <= 4L * 1024 * 1024)
        return JSONObject(readBytes().decodeToString(throwOnInvalidSequence=true))
    }

    private fun persist(target: File, value: LibraryState<T>) {
        val json = JSONObject().put("version",1).put("revision",value.revision)
            .put("enabled",value.enabled).put("automatic",value.automatic)
            .put("entries",JSONArray(value.entries.map(encode)))
        val tmp = File(target.parentFile,"$fileName.tmp")
        try {
            tmp.outputStream().use {
                it.write(json.toString().encodeToByteArray(throwOnInvalidSequence=true))
                it.fd.sync()
            }
            Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            error("保存失败，请检查设备剩余空间")
        } finally { tmp.delete() }
    }

    suspend fun update(expected: Long, change: (LibraryState<T>) -> LibraryState<T>): LibraryState<T> =
        withContext(Dispatchers.IO) {
            gate.withLock {
                val previous = content.value
                val target = checkNotNull(file) { "无法读取本机$label，已保留原文件" }
                check(previous.revision == expected) { label+"已有变化，请重新核对后保存" }
                val changed = change(previous)
                val next = changed.copy(entries=changed.entries.toList(),revision=Math.addExact(expected,1))
                validate(next.entries)
                persist(target,next)
                content.value = next
                next
            }
        }
}

internal class KnowledgeStore(directory: () -> File) {
    val skills = LocalLibrary("技能","agent-skills.json",LibraryState<UserSkill>(enabled=true),::validateSkills,
        { JSONObject().put("name",it.name).put("description",it.description).put("body",it.body).put("enabled",it.enabled) },
        { UserSkill(it.getString("name"),it.getString("description"),it.getString("body"),it.getBoolean("enabled")) })
    val memory = LocalLibrary("记忆","agent-memory.json",LibraryState<MemoryNote>(enabled=false),::validateMemories,
        { JSONObject().put("key",it.key).put("text",it.text).put("enabled",it.enabled) },
        { MemoryNote(it.getString("key"),it.getString("text"),it.getBoolean("enabled")) })

    private val ready = CoroutineScope(Dispatchers.IO).async {
        val dir = try { directory() } catch (_:Exception) {
            skills.unavailable()
            memory.unavailable()
            return@async
        }
        val legacy = File(dir,"agent-knowledge.json")
        // Each half is migrated only if its own destination is absent. A crash after
        // the first atomic rename cannot replay or overwrite that half on restart.
        skills.open(dir,legacy,"skillsEnabled","skillMaintenance","skills")
        memory.open(dir,legacy,"memoryEnabled","autoMemory","memories")
        if (skills.state.value.revision >= 0 && memory.state.value.revision >= 0) legacy.delete()
    }

    val loading get() = skills.state.value.revision == -1L || memory.state.value.revision == -1L
    fun snapshot() = knowledgeSnapshot(skills.state.value,memory.state.value)
    suspend fun current(): KnowledgeState {
        ready.await()
        return snapshot()
    }

    companion object {
        private var instance: KnowledgeStore? = null
        @Synchronized fun shared(context: Context): KnowledgeStore {
            val app = context.applicationContext
            return instance ?: KnowledgeStore { app.noBackupFilesDir }.also { instance=it }
        }
    }
}

internal fun knowledgeSnapshot(skills: LibraryState<UserSkill>, memory: LibraryState<MemoryNote>) =
    KnowledgeState(skills.enabled,skills.automatic,memory.enabled,memory.automatic,
        skills.entries,memory.entries,skills.revision,memory.revision)
