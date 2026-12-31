package com.alky.aide

import android.content.SharedPreferences
import org.json.JSONObject
import java.security.MessageDigest

internal fun chatDigest(value: String): String {
    val bytes=MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
    val hex="0123456789abcdef"
    return buildString(bytes.size*2) {
        for(byte in bytes){val n=byte.toInt() and 255;append(hex[n ushr 4]);append(hex[n and 15])}
    }
}

internal enum class CodexOperation { Chat, Compact, Fork, Review }

/** Reference to one app-server rollout. Never store the provider key or
 * serialized tool definitions here. Authorization is checked on each call. */
internal data class CodexCheckpoint(val scope:String,val thread:String,val turn:String) {
    init {
        require(scope.isNotBlank() && scope.length<=128)
        require(listOf(thread,turn).all {it.length in 1..192 && it.none {c->c.isWhitespace() || c.isISOControl() || c=='/' || c=='\\'}})
    }
    fun encode()=JSONObject().put("scope",scope).put("thread",thread).put("turn",turn)
    fun compatible(current:String,latest:Boolean,attachments:Boolean)=scope==current && latest && !attachments

    companion object {
        fun parse(saved:JSONObject?)=saved?.let {
            runCatching { CodexCheckpoint(it.getString("scope"),it.getString("thread"),it.getString("turn")) }.getOrNull()
        }
    }
}

internal data class CodexSession(
    val previous: String = "",
    val persistent: Boolean = false,
    val operation: CodexOperation = CodexOperation.Chat,
    val argument: String = "",
    val onStatus: (String) -> Unit = {},
    val onPlan: (List<String>) -> Unit = {},
    val onUsage: (ContextUsage) -> Unit = {},
    val effort: String? = null,
    val projectKey: String? = null,
    val skydive: Boolean = false,
    val summary: TurnSummary? = null,
    val pulses: TokenPulse? = null,
    val interactions: Boolean = true,
    val goal:GoalRun?=null,
    val mutation:GoalMutation?=null,
    val checkpoint:CodexCheckpoint?=null,
    val onTurnOpened:(String,String)->Unit={_,_->}
)

// Scope saved history to the account, workspace preferences, model and current grants.
// A local undo or a turn made with another engine invalidates continuation.
internal class ChatBinding(private val prefs: SharedPreferences, private val local: String) {
    private val key = "codex.binding.$local"

    fun load(scope: String, history: String): String {
        val record = prefs.getString(key, null)?.let {runCatching {JSONObject(it)}.getOrNull()} ?: return ""
        return if (record.optString("scope") == scope && record.optString("history") == chatDigest(history))
            record.optString("thread") else ""
    }

    fun save(scope: String, history: String, remote: String) {
        prefs.edit().putString(key, JSONObject().put("scope", scope).put("history", chatDigest(history))
            .put("thread", remote).toString()).apply()
    }

    fun saveTurn(scope:String,history:String,client:CodexAgent,turn:String,tools:Set<String>,record:Boolean=true){
        save(scope,history,client.threadId)
        if(record)prefs.edit().putString("codex.turn.$turn",client.turnId)
            .putString("codex.remote.$turn",client.threadId).putString("codex.scope.$turn",scope)
            .putStringSet("codex.tools.$turn",tools.toSet()).apply()
    }
}
