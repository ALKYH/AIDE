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
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { uiString(R.string.pref_use_the_system_file_picker_933) }
    val bytes = ByteArray(128 * 1024 + 1)
    var count = 0
    requireNotNull(resolver.openInputStream(uri)) { uiString(R.string.pref_cannot_read_the_selected_file) }.use { stream ->
        while (true) {
            val size = stream.read(bytes, count, bytes.size - count)
            if (size < 0) break
            require(size > 0) { uiString(R.string.pref_cannot_read_the_selected_file) }
            count += size
            require(count < bytes.size) { uiString(R.string.pref_skill_md_must_be_at_most) }
        }
    }
    val raw = try {
        bytes.decodeToString(endIndex = count, throwOnInvalidSequence = true)
    } catch (_: java.nio.charset.CharacterCodingException) {
        error(uiString(R.string.pref_select_a_utf_8_skill_md))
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
                    is IllegalArgumentException, is IllegalStateException -> e.localizedMessage ?: uiString(R.string.pref_action_failed_retry)
                    is android.content.ActivityNotFoundException -> uiString(R.string.pref_system_file_picker_unavailable)
                    else -> uiString(R.string.pref_check_file_access_and_free_space)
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
        if (revision == -1L) SettingsInfo(uiString(R.string.pref_loading_939),uiString(R.string.pref_loading_local, prefLabel(label)))
        else SettingsInfo(uiString(R.string.pref_failed_to_load),uiString(R.string.pref_cannot_read_local_disabled_original_file, prefLabel(label)))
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
            require(uri.scheme == ContentResolver.SCHEME_CONTENT) { uiString(R.string.pref_select_a_valid_export_location) }
            val current = store.state.value
            val item = current.entries.firstOrNull { it.name == exportName }
            check(item != null && current.revision == exportRevision) { uiString(R.string.pref_content_changed_confirm_again_before_export) }
            withContext(Dispatchers.IO) {
                requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt")) { uiString(R.string.pref_cannot_write_to_this_location) }.use {
                    it.write(item.toSkillMarkdown().toByteArray())
                }
            }
            Toast.makeText(ctx, uiString(R.string.pref_exported_skill_md), Toast.LENGTH_SHORT).show()
        }
    }

    SettingsSection(uiString(R.string.pref_skill_settings)) {
        SettingsSwitch(uiString(R.string.pref_custom_skills), state.enabled, !busy,
            uiString(R.string.pref_skills_match_by_description_type_name)) { on ->
            change { it.copy(enabled = on) }
        }
        SettingsSwitch(uiString(R.string.pref_let_the_assistant_manage_skills), state.enabled && state.automatic, !busy && state.enabled,
            uiString(R.string.pref_add_edit_or_remove_skills_under)) { on ->
            change { it.copy(automatic = on) }
        }
        SettingsInfo(uiString(R.string.pref_across_projects), uiString(R.string.pref_the_model_sees_skill_names_and), "lock")
    }
    SettingsSection(uiString(R.string.pref_skill_library) + state.entries.size + " / 32") {
        SettingsLink("plus", uiString(R.string.pref_new_skill), enabled = !busy) {
            edit = EditEntry(skill = UserSkill("", "", ""), creating = true)
        }
        SettingsLink("file", uiString(R.string.pref_import_skill_md), uiString(R.string.pref_preview_the_name_description_and_instructions), !busy) {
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
                check(skill in state.entries) { uiString(R.string.pref_skill_changed_reopen_it) }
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
    SettingsSection(uiString(R.string.pref_memory_settings)) {
        SettingsSwitch(uiString(R.string.pref_long_term_memory), state.enabled, !busy,
            if (!state.enabled && state.automatic) uiString(R.string.pref_use_memory_across_chats_and_enable)
            else uiString(R.string.pref_future_chats_can_use_enabled_memories)) { on ->
            change { it.copy(enabled = on) }
        }
        SettingsSwitch(uiString(R.string.pref_manage_memory_automatically), state.enabled && state.automatic, !busy && state.enabled,
            uiString(R.string.pref_explicit_preferences_corrections_and_requests_to)) { on ->
            change { it.copy(automatic = on) }
        }
        SettingsInfo(uiString(R.string.pref_shared_on_this_device), uiString(R.string.pref_shared_across_projects_and_chats_enabled), "lock")
    }
    val characters = state.entries.sumOf { it.key.length + it.text.length }
    SettingsSection(uiString(R.string.pref_memories_962) + state.entries.size + " / 64") {
        SettingsLink("plus", uiString(R.string.pref_new_memory), uiString(R.string.pref_8000_characters, characters), !busy) {
            edit = EditEntry(note = MemoryNote("", ""), creating = true)
        }
        for (note in state.entries) key(note.key) {
            SettingsLink("book", note.key, preview(note.text, note.enabled), !busy) {
                edit = EditEntry(note = note)
            }
        }
        if (state.entries.isNotEmpty()) SettingsAction(uiString(R.string.pref_clear_memory), enabled = !busy) { clear = state }
    }

    DialogRequest(edit) { entry ->
        EntryDialog(entry,busy,failure,::close) { name,_,body,enabled,deleting ->
            val replacement = if (deleting) null else MemoryNote(name.trim(),body.trim(),enabled)
            change { it.copy(entries=it.entries.edited(entry.note.takeUnless { entry.creating },replacement)) }
        }
    }
    DialogRequest(clear) { before ->
        WorkspaceDialog({ clear = null }, uiString(R.string.pref_clear_memory_966), text = {
            Text(uiString(R.string.pref_permanently_delete_all) + before.entries.size + uiString(R.string.pref_local_memories_previously_sent_chat_content))
        }, confirmButton = {
            WorkbenchButton({
                clear = null
                task { store.update(before.revision) { it.copy(entries = emptyList()) } }
            }, enabled = !busy) { Text(uiString(R.string.pref_clear_all)) }
        }, dismissButton = { WorkbenchButton({ clear = null }) { Text(uiString(R.string.pref_cancel)) } })
    }
}

private fun preview(text: String, enabled: Boolean): String {
    val compact = text.replace('\n', ' ').replace('\r', ' ')
    return (if (enabled) "" else uiString(R.string.pref_disabled_970)) + if (compact.length > 52) compact.take(52) + "…" else compact
}

// A background assistant can edit the library while a user is typing.
// Unrelated updates are safe to keep. A changed or removed entry must never be overwritten.
private fun <T : Any> List<T>.edited(original: T?, replacement: T?): List<T> {
    if (original == null) return this + checkNotNull(replacement)
    val index = indexOf(original)
    check(index >= 0) { uiString(R.string.pref_content_changed_or_removed_reopen_it) }
    return toMutableList().also { if (replacement == null) it.removeAt(index) else it[index] = replacement }
}

@Composable private fun EntryDialog(
    entry: EditEntry, busy: Boolean, failure: String?, close: () -> Unit,
    export: ((UserSkill) -> Unit)? = null, save: (String,String,String,Boolean,Boolean) -> Unit
) {
    val skill = entry.skill
    val note = entry.note
    val category = if (skill != null) uiString(R.string.pref_skill_singular) else uiString(R.string.pref_memory_singular)
    val initialName = skill?.name ?: checkNotNull(note).key
    val imported = entry.creating && initialName.isNotEmpty()
    var name by remember(entry) { mutableStateOf(initialName) }
    var description by remember(entry) { mutableStateOf(skill?.description.orEmpty()) }
    var body by remember(entry) { mutableStateOf(skill?.body ?: checkNotNull(note).text) }
    var enabled by remember(entry) { mutableStateOf(skill?.enabled ?: checkNotNull(note).enabled) }
    var deleting by remember(entry) { mutableStateOf(false) }
    val title = when {
        deleting -> uiString(R.string.pref_delete, category)
        imported -> uiString(R.string.pref_import_skill_md)
        entry.creating -> if (skill != null) uiString(R.string.pref_new_skill) else uiString(R.string.pref_new_memory)
        else -> uiString(R.string.pref_edit, category)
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
                Text(uiString(R.string.pref_remove_from_this_device_previously_sent, initialName))
            } else {
                SettingsSwitch(uiString(R.string.pref_enable, category), enabled, !busy, if (imported) uiString(R.string.pref_review_the_source_and_all_instructions) else null) {
                    enabled = it
                }
                AideInput(name, { name = it }, label = if (skill != null) uiString(R.string.pref_skill_name) else uiString(R.string.pref_memory_name), enabled = !busy)
                if (skill != null) {
                    Text(uiString(R.string.pref_use_lowercase_letters_digits_and_hyphens), style = MaterialTheme.typography.bodySmall)
                    AideInput(description, { description = it }, label = uiString(R.string.pref_description), maxLines = 3, enabled = !busy)
                }
                AideInput(body, { body = it }, label = if (skill != null) uiString(R.string.pref_skill_instructions) else uiString(R.string.pref_memory_content),
                    maxLines = if (skill != null) 9 else 6, enabled = !busy)
                val max = if (skill != null) 24000 else 600
                Text(body.length.toString() + uiString(R.string.pref_characters_982, max), style = MaterialTheme.typography.bodySmall,
                    color = if (body.length > max) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (!entry.creating && skill != null && export != null) {
                    val unchanged = skill.name == name && skill.description == description && skill.body == body
                    SettingsLink("release", uiString(R.string.pref_export_skill_md), if (unchanged) "" else uiString(R.string.pref_save_changes_first), !busy && unchanged) {
                        export(skill)
                    }
                }
            }
            if (failure != null) Text(failure, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        WorkbenchButton(::confirm, enabled = !busy && (valid || deleting)) {
            Text(if (deleting) uiString(R.string.pref_confirm_deletion) else uiString(R.string.pref_save))
        }
    }, dismissButton = {
        if (!entry.creating && !deleting) WorkbenchButton({ deleting = true }, enabled = !busy,
            emphasis = WorkbenchEmphasis.Quiet) { Text(uiString(R.string.pref_deleted), color = MaterialTheme.colorScheme.error) }
        WorkbenchButton(::dismiss, enabled = !busy) { Text(uiString(R.string.pref_cancel)) }
    })
}
