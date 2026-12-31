package com.alky.aide

import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject

// Only a program counter and references into the existing chat. No attachment,
// approval, credentials, model output or intermediate prompt is copied here.
internal data class FlowBookmark(val path: String, val pending: String, val needsShare:Boolean=false) {
    companion object {
        fun parse(value: String): FlowBookmark? = if (value.isBlank()) null else runCatching {
            val json = JSONObject(value)
            FlowBookmark(json.getString("path"), json.getString("pending"),json.optBoolean("share"))
        }.getOrNull()
    }
}

internal const val confirmedStepPrefix="你 · 已核验步骤结果 · "
internal data class ConfirmedStep(val bookmark:FlowBookmark, val result:String) {
    init {
        require(bookmark.pending.isNotBlank() && result.isNotBlank() && result.length<=8192)
    }
}

internal fun workspaceStamp(shelf: FlowShelf): String {
    val root = WorkspaceStorage.prefs(shelf.app).getString("root." + shelf.project, "").orEmpty()
    return chatDigest(shelf.project + "\u0000" + root + "\u0000" + shelf.chat.getString("projectType", ""))
}

// Check a fixed-size boundary rather than re-hashing years of chat on every step.
internal fun transcriptStamp(text: String, end: Int): String {
    require(end in 0..text.length)
    return chatDigest(end.toString() + "\u0000" + text.substring((end - 4096).coerceAtLeast(0), end))
}

internal class FlowJournal(private val shelf: FlowShelf, private val flow: SavedFlow) {
    private val key = "checkpoint." + flow.id
    private val definition = shelf.store.getString("item." + flow.id, null)
    private val stamp = workspaceStamp(shelf)
    private val scope = chatDigest(stamp + "\u0000" + definition)
    private var lastFrom = -1
    private var lastSize = 0
    private var lastHash = ""
    private var lastCard = ""
    private fun valid() = definition != null && shelf.store.getString("item." + flow.id, null) == definition &&
        workspaceStamp(shelf) == stamp

    suspend fun restore(confirmation:ConfirmedStep?=null): FlowPosition = withContext(Dispatchers.IO) {
        val json = JSONObject(checkNotNull(shelf.store.getString(key, null)))
        check(!json.optBoolean("share") || confirmation!=null){uiString(R.string.resume_shared_input)}
        if(confirmation!=null)check(confirmation.bookmark==FlowBookmark.parse(json.toString())) {uiString(R.string.resume_changed)}
        val history = shelf.text(flow.thread)
        val bound = json.getInt("end")
        check(valid() && json.getString("scope") == scope && bound in 0..history.length &&
            transcriptStamp(history, bound) == json.getString("anchor") &&
            (json.getString("pending").isNotBlank() || history.length == bound)) { uiString(R.string.resume_changed) }
        lastFrom = json.getInt("from")
        lastSize = json.getInt("size")
        lastHash = json.getString("hash")
        lastCard = json.optString("card")
        val path = json.getString("path")
        val last = when {
            'P' !in path -> ""
            lastCard.isNotEmpty() -> JSONObject(shelf.chat.getString("call.$lastCard", "{}")!!).optString("detail")
            lastFrom >= 0 && lastSize in 0..(bound - lastFrom) ->
                history.substring(lastFrom, lastFrom + lastSize).replace(Regex("\n\n\u2063(?=\u2063*(?:你|助手|工具) · )"), "\n\n")
            else -> ""
        }
        check('P' !in path || chatDigest(last) == lastHash) { uiString(R.string.resume_changed) }
        FlowPosition(path, last)
    }

    suspend fun record(position: FlowPosition, pending: FlowNode?, shared:Boolean=false) = withContext(NonCancellable + Dispatchers.IO) {
        check(valid()) { uiString(R.string.resume_changed) }
        val history = shelf.text(flow.thread)
        if (pending == null && position.path.lastOrNull() == 'P') {
            val prefix=if(history.endsWith(encodeChatLine(confirmedStepPrefix+position.last)))confirmedStepPrefix else "助手 · "
            val encoded = encodeChatLine(prefix + position.last)
            lastFrom = if (history.endsWith(encoded)) history.length - encoded.length + prefix.length else -1
            lastSize = encoded.length - prefix.length
            lastHash = chatDigest(position.last)
            lastCard = if (lastFrom >= 0) "" else history.takeLast(90).substringAfterLast("工具 · @", "")
                .takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,64}")) }.orEmpty()
        }
        val entry = JSONObject().put("scope", scope).put("path", position.path)
            .put("pending", pending?.id.orEmpty()).put("end", history.length)
            .put("share",shared && pending!=null && position.path.isEmpty())
            .put("anchor", transcriptStamp(history, history.length))
            .put("from", lastFrom).put("size", lastSize).put("hash", lastHash).put("card", lastCard)
        // A synchronous barrier fences earlier asynchronous chat writes before moving the cursor.
        check(shelf.chat.edit().commit() && shelf.store.edit().putString(key, entry.toString()).commit()) {
            uiString(R.string.resume_cannot_save)
        }
    }

    suspend fun clear() = withContext(NonCancellable + Dispatchers.IO) {
        check(shelf.store.edit().remove(key).commit()) { uiString(R.string.resume_cannot_save) }
    }
}
