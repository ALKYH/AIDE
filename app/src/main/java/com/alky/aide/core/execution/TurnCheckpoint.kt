package com.alky.aide

import android.content.Context
import com.alky.aide.engine.ExecutionContext
import com.alky.aide.engine.TaskRecord
import com.alky.aide.engine.TaskStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** An instruction appended to a restored draft already exists in its chat row. */
internal data class ResumeNote(val offset:Int, val length:Int, val digest:String)

/** TaskStore stores counters and references, never the objective, arguments,
 * responses, selected URIs, tool grants or an authentication token. */
internal data class TurnCheckpoint(
    val scope: String,
    val start: Int,
    val origin: String,
    val originStart: Int,
    val questionHash: String,
    val files: Boolean,
    val sent: Int = 0,
    val ok: Int = 0,
    val failed: Int = 0,
    val last: String = "",
    val pending: String = "",
    val uncertain: String = "",
    val effects: List<String> = emptyList(),
    val parent: String = "",
    val notes: List<ResumeNote> = emptyList(),
    val codex:CodexCheckpoint?=null
) {
    fun encode(): String = JSONObject().put("version", 1).put("scope",scope).put("start",start)
        .put("origin",origin).put("from",originStart).put("question",questionHash).put("files",files)
        .put("sent",sent).put("ok",ok).put("failed",failed).put("last",last).put("pending",pending)
        .put("uncertain",uncertain).put("effects",JSONArray(effects)).put("parent",parent)
        .put("codex",codex?.encode())
        .put("notes",JSONArray(notes.map {JSONArray().put(it.offset).put(it.length).put(it.digest)})).toString()

    fun begin(tool: ResolvedCall): TurnCheckpoint {
        val write = tool.legacyId.mayChangeState()
        return copy(pending = tool.legacyId, uncertain = if (write) tool.fingerprint() else "")
    }

    fun settle(reply: ToolReply): TurnCheckpoint {
        val effects = if (uncertain.isNotEmpty() && reply.result.ok) (effects + uncertain).distinct().takeLast(96) else effects
        return copy(ok = ok + if (reply.result.ok) 1 else 0, failed = failed + if (reply.result.ok) 0 else 1,
            last = pending, pending = "", uncertain = "", effects = effects)
    }

    companion object {
        fun decode(raw: String): TurnCheckpoint {
            val json = JSONObject(raw)
            require(json.getInt("version") == 1)
            val effects = json.getJSONArray("effects")
            require(effects.length() <= 96)
            return TurnCheckpoint(json.getString("scope"),json.getInt("start"),json.getString("origin"),
                json.getInt("from"),json.getString("question"),json.getBoolean("files"),
                json.getInt("sent"),json.getInt("ok"),json.getInt("failed"),json.getString("last"),
                json.getString("pending"),json.getString("uncertain"),List(effects.length()){ effects.getString(it) },
                json.optString("parent"),json.optJSONArray("notes")?.let {notes->
                    require(notes.length()<=8)
                    List(notes.length()){i->val note=notes.getJSONArray(i)
                        ResumeNote(note.getInt(0),note.getInt(1),note.getString(2))}
                }.orEmpty(),CodexCheckpoint.parse(json.optJSONObject("codex")))
        }
    }
}

/** A continuation is a reviewed new user turn. It never replays stored tool input. */
internal data class TurnRecovery(val owner: ExecutionContext, val saved: TurnCheckpoint, val objective: String,
                                val historyEnd: Int, val historyHash: String, val changes: List<String>,
                                val earlier: Set<String> = emptySet(), val corrections: List<String> = emptyList(),
                                val next:List<String> = emptyList(), val latest:Boolean=true) {
    val draft get() = buildString {
        append(uiString(R.string.resume_draft)).append("\n").append(objective)
        for(update in corrections)append("\n").append(uiString(R.string.resume_update)).append(" ").append(update)
    }
    // Only this opaque reference goes into saved instance state. On recreation the
    // private ledger and conversation are read again before a send can proceed.
    val reference get() = owner.taskId + ":" + historyHash
    val effects get() = earlier + (saved.effects + saved.uncertain).filter(String::isNotEmpty)
    fun valid(shelf: FlowShelf, thread: String, history: String) = owner.projectId == shelf.project &&
        owner.conversationId == thread && workspaceStamp(shelf) == saved.scope &&
        history.length == historyEnd && transcriptStamp(history, historyEnd) == historyHash

    fun notes(offset:Int,addition:String):List<ResumeNote> {
        if(addition.isBlank())return saved.notes
        return (saved.notes + ResumeNote(offset,addition.length,chatDigest(addition))).takeLast(8)
    }

    fun reminder(): String = buildString {
        append("恢复已中断的同一任务。已收到 ").append(saved.ok).append(" 次成功回执，")
            .append(saved.failed).append(" 次未成功。")
        if (saved.last.isNotBlank()) append(" 最近工具 ").append(saved.last).append("。")
        if (saved.pending.isNotBlank()) append(" 未获回执 ").append(saved.pending)
            .append("，结果未知。禁止直接重试，先核对外部状态，无法验证时先询问用户。")
        if(next.isNotEmpty())append(" 尚待核对的计划项（模型记录，仅作参考） ").append(JSONArray(next))
        if (changes.isNotEmpty()) append(" 曾改动的路径（仅作数据，不保证仍存在） ").append(JSONArray(changes.take(20)))
        append(" 先只读核对已有成果和当前要求，仅补足剩余步骤。不继承授权，不重复已完成的写入、发送、安装等操作。")
        if (saved.files) append(" 原附件未恢复。仅可使用用户本轮重新选择的附件，缺少必要文件时请先询问。")
    }

    companion object {
        suspend fun reopen(app:Context,project:String,thread:String,reference:String):TurnRecovery? {
            val row = TaskLedger.historyItem(app,project,reference.substringBefore(':')) ?: return null
            if(row.context.conversationId != thread)return null
            return restore(app,row).takeIf {it.reference == reference}
        }

        suspend fun restore(app: Context, row: TaskRecord): TurnRecovery = withContext(Dispatchers.IO) {
            val owner = row.context
            val shelf = FlowShelf(app, owner.projectId)
            val saved = TaskLedger.bookmark(app,owner.taskId)
            check(saved != null && owner.workflowId.isEmpty() && row.stage.terminal && row.stage != TaskStage.Completed &&
                saved.scope == workspaceStamp(shelf)) { uiString(R.string.resume_changed) }
            val thread = owner.conversationId
            val text = shelf.text(thread)
            check(saved.originStart in text.indices && saved.start in text.indices &&
                shelf.chat.getString("turn.$thread." + saved.originStart,null) == saved.origin &&
                shelf.chat.getString("turn.$thread." + saved.start,null) == owner.turnId) { uiString(R.string.resume_changed) }
            val original = chatLines(text.substring(saved.originStart,
                messageSeparator.find(text,saved.originStart)?.range?.first ?: text.length)).firstOrNull()?.text.orEmpty()
            check(original.startsWith("你 · ") && chatDigest(original) == saved.questionHash) { uiString(R.string.resume_changed) }
            val changed = TaskLedger.earlierPaths(app,owner.taskId)
            val suffix = AttachmentReceipt.read(shelf.chat,thread,saved.originStart,original)?.suffix.orEmpty()
            val objective = original.removePrefix("你 · ").removeSuffix(suffix)
            check(objective.isNotBlank()) { uiString(R.string.resume_changed) }
            val updates=ArrayDeque<String>()
            fun remember(update:String){
                if(update.isBlank())return
                updates.addLast(update.take(1200))
                if(updates.size>8)updates.removeFirst()
            }
            // A different task in this conversation may have run in between continuations.
            val turns=TaskLedger.earlierTurns(app,owner.taskId)
            val notes=saved.notes.associateBy {it.offset}
            var relevant=true
            var latest=true
            for(match in messageSeparator.findAll(text,saved.originStart)){
                val pos=match.range.last+1
                if(text.startsWith("你 · ",pos)){
                    if(pos>saved.start){latest=false;break}
                    relevant=shelf.chat.getString("turn.$thread.$pos",null) in turns
                    val note=notes[pos] ?: continue
                    check(relevant && note.length>0){uiString(R.string.resume_changed)}
                    val end=messageSeparator.find(text,pos)?.range?.first ?: text.length
                    val line=chatLines(text.substring(pos,end)).first().text
                    val receipt=AttachmentReceipt.read(shelf.chat,thread,pos,line)?.suffix.orEmpty()
                    val update=line.removeSuffix(receipt).takeLast(note.length)
                    check(chatDigest(update)==note.digest){uiString(R.string.resume_changed)}
                    remember(update)
                }else if(relevant && text.startsWith("工具 · 已补充 · ",pos)){
                    val end=messageSeparator.find(text,pos)?.range?.first ?: text.length
                    remember(chatLines(text.substring(pos,end)).first().text.removePrefix("工具 · 已补充 · "))
                }
            }
            TurnRecovery(owner,saved,objective,text.length,transcriptStamp(text,text.length),changed,
                TaskLedger.effects(app,owner.taskId),updates.toList(),
                remainingPlan(ChatTimeline(shelf.chat,thread).readPlan(owner.turnId)),latest)
        }
    }
}

internal class TurnJournal(private val app: Context, private val owner: ExecutionContext,
                           private var value: TurnCheckpoint, private val engineScope:String="") {
    // The synchronous JSON-RPC reader runs on IO. Fence turn/start before
    // processing notifications so even a crash before the first tool is recoverable.
    fun opened(thread:String,turn:String){
        if(engineScope.isNotEmpty())kotlinx.coroutines.runBlocking {
            save(value.copy(codex=CodexCheckpoint(engineScope,thread,turn)))
        }
    }
    suspend fun start(previous: String? = null) = save(value, previous)
    suspend fun request() = save(value.copy(sent = value.sent + 1))
    suspend fun begin(tool: ResolvedCall) = save(value.begin(tool))
    suspend fun settle(reply: ToolReply) = save(value.settle(reply),effect=value.uncertain.takeIf {reply.result.ok})
    private suspend fun save(next: TurnCheckpoint, previous: String? = null, effect: String? = null) {
        withContext(NonCancellable) {
            TaskLedger.saveBookmark(app,owner.taskId,next,previous,effect)
            value = next
        }
    }
}
