package com.alky.aide

import android.content.ContentResolver
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val skillsPage = "技能"
internal const val memoryPage = "记忆"

private fun readSkill(resolver: ContentResolver, uri: Uri): UserSkill {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请通过系统文件选择器打开文档" }
    val bytes = ByteArray(128 * 1024 + 1)
    var count = 0
    requireNotNull(resolver.openInputStream(uri)) { "无法读取所选文件" }.use { stream ->
        while (true) {
            val size = stream.read(bytes, count, bytes.size - count)
            if (size < 0) break
            require(size > 0) { "无法读取所选文件" }
            count += size
            require(count < bytes.size) { "SKILL.md 不能超过 128 KiB" }
        }
    }
    val raw = try {
        bytes.decodeToString(endIndex = count, throwOnInvalidSequence = true)
    } catch (_: java.nio.charset.CharacterCodingException) {
        error("请选择 UTF-8 编码的 SKILL.md 文件")
    }
    return parseSkillMarkdown(raw).copy(enabled = false)
}

private data class EditEntry(val skill: UserSkill? = null, val note: MemoryNote? = null, val creating: Boolean = false)

private class LibraryActions<T>(
    private val store: LocalLibrary<T>,
    val ctx: android.content.Context,
    private val scope: kotlinx.coroutines.CoroutineScope
) {
    var busy by mutableStateOf(false)
    var edit by mutableStateOf<EditEntry?>(null)
    var failure by mutableStateOf<String?>(null)

    fun task(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is IllegalArgumentException, is IllegalStateException -> e.localizedMessage ?: "操作失败，请重试"
                    is android.content.ActivityNotFoundException -> "系统文件选择器不可用"
                    else -> "无法访问文件，请检查授权和存储空间"
                }
                if (edit != null) failure = message else Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }
    fun change(update: (LibraryState<T>) -> LibraryState<T>) {
        val revision = store.state.value.revision
        task {
            store.update(revision, update)
            edit = null
        }
    }

    fun close() {
        if (!busy) {
            edit = null
            failure = null
        }
    }
}

@Composable private fun <T> rememberActions(store: LocalLibrary<T>): LibraryActions<T> {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(store,ctx,scope) { LibraryActions(store,ctx,scope) }
}

@Composable private fun loaded(revision: Long, label: String): Boolean {
    if (revision >= 0) return true
    SettingsCard {
        if (revision == -1L) SettingsInfo("正在读取","正在载入本机$label…")
        else SettingsInfo("读取失败","无法读取本机$label，已停用并保留原文件")
    }
    return false
}

@Composable internal fun <T> GuideLibrary(
    store: LocalLibrary<T>, title: String, summary: String, automatic: String, icon: String,
    manage: String, open: () -> Unit
) = with(rememberActions(store)) {
    val state by store.state.collectAsState()
    if (!loaded(state.revision, title)) return@with
    SettingsCard {
        SettingsSwitch(title, state.enabled, !busy, summary) { on -> change { it.copy(enabled = on) } }
        PanelExpansion(state.enabled) {
            Column {
                SettingsSwitch(automatic, state.automatic, !busy) { on -> change { it.copy(automatic = on) } }
                SettingsLink(icon, manage, enabled = !busy, open = open)
            }
        }
    }
}

@Composable internal fun SkillSettings(store: LocalLibrary<UserSkill>) = with(rememberActions(store)) {
    val state by store.state.collectAsState()
    if (!loaded(state.revision,skillsPage)) return@with
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) task {
            val skill = withContext(Dispatchers.IO) { readSkill(ctx.contentResolver, uri) }
            edit = EditEntry(skill = skill, creating = true)
        }
    }
    var exportName by rememberSaveable { mutableStateOf("") }
    var exportRevision by rememberSaveable { mutableLongStateOf(-1L) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) task {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请选择有效的导出位置" }
            val current = store.state.value
            val item = current.entries.firstOrNull { it.name == exportName }
            check(item != null && current.revision == exportRevision) { "内容已更新，请重新确认后导出" }
            withContext(Dispatchers.IO) {
                requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt")) { "无法写入所选位置" }.use {
                    it.write(item.toSkillMarkdown().toByteArray())
                }
            }
            Toast.makeText(ctx, "已导出 SKILL.md", Toast.LENGTH_SHORT).show()
        }
    }

    SettingsSection("技能设置") {
        SettingsSwitch("自定义技能", state.enabled, !busy,
            "助手按描述选用，也可输入 /名称 或 \$名称 后接任务。内置快捷操作独立可用。") { on ->
            change { it.copy(enabled = on) }
        }
        SettingsSwitch("允许助手维护技能", state.enabled && state.automatic, !busy && state.enabled,
            "执行时按审批设置增删或修改技能。完全访问模式下免确认。") { on ->
            change { it.copy(automatic = on) }
        }
        SettingsInfo("跨项目使用", "启用后，模型可以看到技能名称和简介，按需读取指令。导入的技能默认停用。", "lock")
    }
    SettingsSection("技能库 · " + state.entries.size + " / 32") {
        SettingsLink("plus", "新建技能", enabled = !busy) {
            edit = EditEntry(skill = UserSkill("", "", ""), creating = true)
        }
        SettingsLink("file", "导入 SKILL.md", "仅导入名称、描述和指令，保存前可预览", !busy) {
            task { importer.launch(arrayOf("*/*")) }
        }
        for (skill in state.entries) key(skill.name) {
            SettingsLink("skill", "/" + skill.name, preview(skill.description, skill.enabled), !busy) {
                edit = EditEntry(skill = skill)
            }
        }
    }
    DialogRequest(edit) { entry ->
        EntryDialog(entry,busy,failure,::close,export={ skill ->
            task {
                check(skill in state.entries) { "技能已更改，请重新打开" }
                exportName = skill.name
                exportRevision = state.revision
                exporter.launch("SKILL.md")
            }
        }) { name,description,body,enabled,deleting ->
            val replacement = if (deleting) null else UserSkill(name.trim(),description.trim(),body,enabled)
            change { it.copy(entries=it.entries.edited(entry.skill.takeUnless { entry.creating },replacement)) }
        }
    }
}

@Composable internal fun MemorySettings(store: LocalLibrary<MemoryNote>) = with(rememberActions(store)) {
    val state by store.state.collectAsState()
    if (!loaded(state.revision,memoryPage)) return@with
    var clear by remember { mutableStateOf<LibraryState<MemoryNote>?>(null) }
    SettingsSection("记忆设置") {
        SettingsSwitch("持久记忆", state.enabled, !busy,
            if (!state.enabled && state.automatic) "开启后可跨对话引用记忆，并启用自动整理。"
            else "后续对话可引用已启用的记忆。关闭后保留本机记录。") { on ->
            change { it.copy(enabled = on) }
        }
        SettingsSwitch("自动整理记忆", state.enabled && state.automatic, !busy && state.enabled,
            "表达长期偏好、明确纠正或要求记住时，助手可自动写入。其他写入与遗忘遵循审批设置。") { on ->
            change { it.copy(automatic = on) }
        }
        SettingsInfo("本机共享", "跨项目和对话使用。启用的内容可能发送给当前模型。请勿写入密码或密钥，删除本机记录无法撤回已发送的内容。", "lock")
    }
    val characters = state.entries.sumOf { it.key.length + it.text.length }
    SettingsSection("记忆库 · " + state.entries.size + " / 64") {
        SettingsLink("plus", "新增记忆", "已使用 $characters / 8000 字符", !busy) {
            edit = EditEntry(note = MemoryNote("", ""), creating = true)
        }
        for (note in state.entries) key(note.key) {
            SettingsLink("book", note.key, preview(note.text, note.enabled), !busy) {
                edit = EditEntry(note = note)
            }
        }
        if (state.entries.isNotEmpty()) SettingsAction("清空记忆", enabled = !busy) { clear = state }
    }

    DialogRequest(edit) { entry ->
        EntryDialog(entry,busy,failure,::close) { name,_,body,enabled,deleting ->
            val replacement = if (deleting) null else MemoryNote(name.trim(),body.trim(),enabled)
            change { it.copy(entries=it.entries.edited(entry.note.takeUnless { entry.creating },replacement)) }
        }
    }
    DialogRequest(clear) { before ->
        WorkspaceDialog({ clear = null }, "清空记忆？", text = {
            Text("将永久删除本机全部 " + before.entries.size + " 条记忆。已发送的对话内容仍会保留。")
        }, confirmButton = {
            WorkbenchButton({
                clear = null
                task { store.update(before.revision) { it.copy(entries = emptyList()) } }
            }, enabled = !busy) { Text("确认清空") }
        }, dismissButton = { WorkbenchButton({ clear = null }) { Text("取消") } })
    }
}

private fun preview(text: String, enabled: Boolean): String {
    val compact = text.replace('\n', ' ').replace('\r', ' ')
    return (if (enabled) "" else "已停用 · ") + if (compact.length > 52) compact.take(52) + "…" else compact
}

// A background assistant can edit the library while a user is typing.
// Unrelated updates are safe to keep. A changed or removed entry must never be overwritten.
private fun <T : Any> List<T>.edited(original: T?, replacement: T?): List<T> {
    if (original == null) return this + checkNotNull(replacement)
    val index = indexOf(original)
    check(index >= 0) { "这条内容已更新或移除，请重新打开" }
    return toMutableList().also { if (replacement == null) it.removeAt(index) else it[index] = replacement }
}

@Composable private fun EntryDialog(
    entry: EditEntry, busy: Boolean, failure: String?, close: () -> Unit,
    export: ((UserSkill) -> Unit)? = null, save: (String,String,String,Boolean,Boolean) -> Unit
) {
    val skill = entry.skill
    val note = entry.note
    val category = if (skill != null) "技能" else "记忆"
    val initialName = skill?.name ?: checkNotNull(note).key
    val imported = entry.creating && initialName.isNotEmpty()
    var name by remember(entry) { mutableStateOf(initialName) }
    var description by remember(entry) { mutableStateOf(skill?.description.orEmpty()) }
    var body by remember(entry) { mutableStateOf(skill?.body ?: checkNotNull(note).text) }
    var enabled by remember(entry) { mutableStateOf(skill?.enabled ?: checkNotNull(note).enabled) }
    var deleting by remember(entry) { mutableStateOf(false) }
    val title = when {
        deleting -> "删除$category？"
        imported -> "导入 SKILL.md"
        entry.creating -> if (skill != null) "新建技能" else "新增记忆"
        else -> "编辑$category"
    }
    val valid = name.isNotBlank() && body.isNotBlank() && (skill == null || description.isNotBlank())

    fun confirm() = save(name,description,body,enabled,deleting)
    fun dismiss() {
        if (busy) return
        if (deleting) deleting = false else close()
    }

    WorkspaceDialog(::dismiss, title, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (deleting) {
                Text("将从本机移除「$initialName」。已发送的对话内容仍会保留。")
            } else {
                SettingsSwitch("启用此$category", enabled, !busy, if (imported) "请检查技能来源和全部指令后再启用。" else null) {
                    enabled = it
                }
                AideInput(name, { name = it }, label = category + "名称", enabled = !busy)
                if (skill != null) {
                    Text("使用小写英文字母、数字和连字符，例如 code-review。", style = MaterialTheme.typography.bodySmall)
                    AideInput(description, { description = it }, label = "用途描述", maxLines = 3, enabled = !busy)
                }
                AideInput(body, { body = it }, label = if (skill != null) "技能指令" else "记忆内容",
                    maxLines = if (skill != null) 9 else 6, enabled = !busy)
                val max = if (skill != null) 24000 else 600
                Text(body.length.toString() + " / $max 字符", style = MaterialTheme.typography.bodySmall,
                    color = if (body.length > max) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (!entry.creating && skill != null && export != null) {
                    val unchanged = skill.name == name && skill.description == description && skill.body == body
                    SettingsLink("release", "导出 SKILL.md", if (unchanged) "" else "请先保存修改", !busy && unchanged) {
                        export(skill)
                    }
                }
            }
            if (failure != null) Text(failure, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        WorkbenchButton(::confirm, enabled = !busy && (valid || deleting)) {
            Text(if (deleting) "确认删除" else "保存")
        }
    }, dismissButton = {
        if (!entry.creating && !deleting) WorkbenchButton({ deleting = true }, enabled = !busy,
            emphasis = WorkbenchEmphasis.Quiet) { Text("删除", color = MaterialTheme.colorScheme.error) }
        WorkbenchButton(::dismiss, enabled = !busy) { Text("取消") }
    })
}
