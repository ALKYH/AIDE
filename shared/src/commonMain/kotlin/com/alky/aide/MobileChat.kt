package com.alky.aide

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
internal data class Reference(val label: String, val code: String)

@Serializable
internal data class FileEdit(val path: String, val before: String, val after: String, val created: Boolean = false)

@Serializable
internal data class Receipt(val name: String, val text: String, val failed: Boolean = false)

@Serializable
internal data class ChatTurn(
    val question: String,
    val reference: Reference? = null,
    val answer: String = "",
    val receipts: List<Receipt> = emptyList(),
    val edits: List<FileEdit> = emptyList(),
    val supplements: List<String> = emptyList(),
    val error: String = "",
    val undone: Boolean = false,
    val steps: List<String> = emptyList(),
    val provider: String = "",
    val model: String = "",
) {
    fun prompt() = question + (reference?.let { "\n\n引用 · ${it.label}\n${it.code}" } ?: "")
    fun history() = listOf(
        params("role" to "user", "content" to (listOf(prompt()) + supplements).joinToString("\n")),
        params("role" to "assistant", "content" to answer.ifBlank {
            receipts.joinToString("\n") { it.name + " · " + it.text.takeLast(500) }
        })
    )
}

@Serializable
internal data class ChatThread(
    val turns: List<ChatTurn> = emptyList(),
    val draft: String = "",
    val reference: Reference? = null,
) {
    val title get() = turns.firstOrNull()?.question?.take(40) ?: draft.take(40).ifBlank { "新对话" }
}

@Serializable
internal data class ChatBook(
    val threads: List<ChatThread> = listOf(ChatThread()),
    val model: String = "",
    val source: String = "auto",
    val directEndpoint: String = "",
    val directModel: String = "",
    val options: ChatOptions = ChatOptions(),
    val task: String = "",
) {
    fun forStorage() = if (options.drafts) this else copy(threads = threads.map { it.copy(draft = "", reference = null) })
}

internal data class Clarification(val question: String, val response: CompletableDeferred<String>)
internal data class Review(val title: String, val detail: String, val decision: CompletableDeferred<Boolean>)

internal class MobileChat(
    private val remote: RemoteProject?,
    val info: ServiceInfo?,
    initial: ChatBook,
    private val dirty: (String) -> Boolean,
    private val refresh: suspend () -> Unit
) {
    var book by mutableStateOf(initial.copy(model = initial.model.takeIf { it in info?.models.orEmpty() }
        ?: info?.models?.firstOrNull().orEmpty()))
        private set
    var services: MobileServices? = null
    private fun taskState(state: String) { services?.taskState?.invoke(state) }
    var checkpoint: suspend () -> Unit = {}
    var outcome by mutableStateOf("")
        private set
    var localFiles: ProjectFiles? = null
    var profile by mutableStateOf(DirectProfile())
    val options get() = book.options
    val source get() = when (book.source) {
        "direct" -> "direct"
        "local" -> "local"
        else -> if (info?.models.isNullOrEmpty()) "local" else "host"
    }
    val hostRestrictsTools get() = source == "host" && info?.modelTools == false
    private fun allowedTools() = if (hostRestrictsTools) emptySet()
        else options.allowed(remote != null, !info?.tasks.isNullOrEmpty())
    val models get() = when (source) {
        "direct" -> if (profile.endpoint == book.directEndpoint) profile.models else emptyList()
        "host" -> info?.models.orEmpty()
        else -> emptyList()
    }
    val selected get() = if (source == "direct") book.directModel.takeIf { it in models }
        ?: models.firstOrNull().orEmpty() else if (source == "host") book.model else ""
    val provider get() = if (source == "direct") profile.endpoint else source
    val thread get() = book.threads.first()
    var active by mutableStateOf(false)
        private set
    var review by mutableStateOf<Review?>(null)
        private set
    var question by mutableStateOf<Clarification?>(null)
        private set
    var live by mutableStateOf<Receipt?>(null)
        private set
    var queued by mutableStateOf("")
        private set
    var notice by mutableStateOf("")
    private var job: Job? = null
    private var changed = false

    private fun update(next: ChatThread) {
        book = book.copy(threads = listOf(next) + book.threads.drop(1))
    }
    private fun revise(change: (ChatTurn) -> ChatTurn) {
        update(thread.copy(turns = thread.turns.dropLast(1) + change(thread.turns.last())))
    }
    fun draft(text: String) = update(thread.copy(draft = text.take(16000)))
    fun attach(ref: Reference?) = update(thread.copy(reference = ref))
    fun model(name: String) {
        if (active || name !in models) return
        book = if (source == "direct") book.copy(directModel = name) else book.copy(model = name)
    }

    fun use(source: String, config: DirectProfile = profile) {
        if (active) return
        profile = config
        book = if (source == "direct") book.copy(source = source, directEndpoint = config.endpoint, directModel = config.model)
            else book.copy(source = source)
        notice = ""
    }

    fun configure(next: ChatOptions) { if (!active) book = book.copy(options = next) }
    fun task(next: String) { if (next in info?.tasks.orEmpty()) book = book.copy(task = next) }
    fun clearHistory() {
        if (!active) {
            book = book.copy(threads = listOf(ChatThread()))
            notice = ""
        }
    }

    suspend fun testHost(name: String) {
        val probe = listOf(params("role" to "user", "content" to "Reply OK."))
        val result = checkNotNull(remote).completion(chatRequest(name, probe, options.copy(instruction = ""),
            emptySet(), emptyList(), false)) {}
        require(result.value("text").isNotBlank()) { "模型未返回文本" }
    }

    fun retry(scope: CoroutineScope, doc: Document?, turn: ChatTurn) {
        if (active) return
        val pending = thread.draft
        val reference = thread.reference
        draft((listOf(turn.question) + turn.supplements).joinToString("\n"))
        attach(turn.reference)
        send(scope, doc)
        draft(pending)
        attach(reference)
    }

    fun select(index: Int) {
        if (active) return
        val current = book.threads[index]
        book = book.copy(threads = listOf(current) + book.threads.filterIndexed { i, _ -> i != index })
    }

    fun newThread(fork: Int? = null) {
        if (active) return
        val history = fork?.let { thread.turns.take(it + 1).map { turn -> turn.copy(edits = emptyList()) } }.orEmpty()
        book = book.copy(threads = listOf(ChatThread(history)) + book.threads.filter { it != ChatThread() })
    }

    fun removeThread(index: Int) {
        if (!active) book = book.copy(threads = book.threads.filterIndexed { i, _ -> i != index }.ifEmpty { listOf(ChatThread()) })
    }

    fun stop() { job?.cancel() }
    fun supplement() {
        if (!active || queued.isNotBlank() || thread.draft.isBlank()) return
        queued = thread.draft
        draft("")
    }

    private suspend fun approve(title: String, details: String): Boolean {
        val gate = Review(title, details, CompletableDeferred())
        review = gate
        if (outcome == "running") taskState("approval")
        return try { withTimeoutOrNull(180000) { gate.decision.await() } ?: false }
        finally { review = null; if (outcome == "running") taskState("running") }
    }

    private suspend fun call(name: String, args: JsonObject, manual: Boolean = false): String {
        val project = remote ?: localFiles
        val available = allowedTools()
        if (!manual && name !in available) {
            val rejection = Receipt("已拦截 · $name", "助手权限未开启", failed = true)
            revise { it.copy(receipts = it.receipts + rejection) }
            return rejection.text
        }
        val path = args.value("path")
        val task = args.value("task")
        val caption = when (name) {
            "run_task" -> "运行任务 · $task"
            "read_file" -> "读取文件 · $path"
            "list_files" -> "列出文件"
            "git_status" -> "Git 变更"
            "git_diff" -> "工作区差异 · $path"
            "replace_text" -> "修改文件 · $path"
            "create_file" -> "新建文件 · $path"
            "ask_user" -> "提问 · " + args.value("question")
            "update_plan" -> "任务清单"
            else -> "未知工具 · $name"
        }
        var receipt = Receipt(caption, "")
        try {
            if (name == "run_task") require(task in info?.tasks.orEmpty()) { "服务端未授权此任务" }
            if (name == "ask_user") {
                val prompt = Clarification(args.value("question"), CompletableDeferred())
                question = prompt
                taskState("question")
                val response = try { withTimeoutOrNull(300000) { prompt.response.await() } }
                    finally { question = null; taskState("running") }
                receipt = receipt.copy(text = response?.takeIf(String::isNotBlank) ?: "用户已跳过")
                return receipt.text
            }
            if (name == "update_plan") {
                val steps = args.value("steps").lines().take(32).map { it.take(320) }
                revise { it.copy(steps = steps) }
                receipt = receipt.copy(text = "已更新")
                return receipt.text
            }
            if (!manual) {
                val detail = when (name) {
                    "create_file" -> args.value("text")
                    "replace_text" -> "替换前\n${args.value("before")}\n\n替换后\n${args.value("after")}"
                    "run_task" -> "在远程工程执行任务，输出将发送给当前模型。"
                    else -> "将结果提供给当前模型。"
                }
                check(approve(caption, detail)) { "已拒绝或确认超时" }
            }
            live = receipt
            val output = when (name) {
                "list_files" -> withContext(Dispatchers.Default) { checkNotNull(project).list().joinToString("\n") }
                "read_file" -> withContext(Dispatchers.Default) { checkNotNull(project).read(path) }
                "git_status" -> checkNotNull(remote).git().changes.joinToString("\n") { "${it.path} · ${it.index.orEmpty()} ${it.worktree.orEmpty()}" }
                "git_diff" -> checkNotNull(remote).diff(path)
                "run_task" -> {
                    changed = true
                    checkNotNull(remote).execute(task) { live = receipt.copy(text = it) }.ifEmpty { "任务完成" }
                }
                "create_file" -> {
                    check(!dirty(path)) { "文件存在未保存编辑" }
                    val text = args.getValue("text").jsonPrimitive.content
                    withContext(Dispatchers.Default) { checkNotNull(project).save(path, text, null) }
                    changed = true
                    revise { it.copy(edits = it.edits + FileEdit(path, "", text, created = true)) }
                    "已新建 $path"
                }
                "replace_text" -> {
                    check(!dirty(path)) { "文件存在未保存编辑" }
                    val before = args.value("before")
                    val after = args.getValue("after").jsonPrimitive.content
                    val source = withContext(Dispatchers.Default) { checkNotNull(project).read(path) }
                    require(before.isNotEmpty() && source.indexOf(before) >= 0 &&
                        source.indexOf(before) == source.lastIndexOf(before)) { "原文缺失或不唯一" }
                    val next = source.replaceFirst(before, after)
                    val edits = thread.turns.last().edits
                    val first = edits.firstOrNull { it.path == path }
                    check(first == null || first.after == source) { "文件已被其他操作更改" }
                    withContext(Dispatchers.Default) { checkNotNull(project).save(path, next, source) }
                    changed = true
                    revise { it.copy(edits = edits.filterNot { e -> e.path == path } +
                        FileEdit(path, first?.before ?: source, next, first?.created == true)) }
                    "已修改 $path"
                }
                else -> error("工具不可用")
            }
            receipt = receipt.copy(text = output.takeLast(24000))
            return output.take(16000)
        } catch (e: CancellationException) {
            receipt = receipt.copy(text = "已停止", failed = true)
            throw e
        } catch (e: Exception) {
            receipt = receipt.copy(text = listOfNotNull(live?.text?.takeLast(8000), e.message).joinToString("\n"), failed = true)
            if (manual) throw e
            return "操作未完成 · ${receipt.text}"
        } finally {
            live = null
            if (name != "update_plan") revise { it.copy(receipts = it.receipts + receipt) }
        }
    }

    private suspend fun converse(turn: ChatTurn) {
        val direct = source == "direct"
        val config = profile
        val preferences = options
        val allowed = allowedTools()
        val service = services
        val key = if (direct) checkNotNull(service).secret("model", config.endpoint, config.rememberKey) else ""
        val messages = thread.turns.dropLast(1).filter { !it.undone && it.error.isBlank() &&
            !it.question.startsWith("/") && (it.provider == turn.provider ||
                it.provider.isEmpty() && !direct) }.takeLast(preferences.context).flatMap { it.history() }.toMutableList()
        messages.add(params("role" to "user", "content" to turn.prompt()))
        while (true) {
            kotlinx.coroutines.yield()
            val prefix = thread.turns.last().answer.let { if (it.isEmpty()) it else it + "\n\n" }
            val payload = chatRequest(turn.model, messages, preferences, allowed, info?.tasks.orEmpty(), direct)
            fun partial(text: String) { revise { it.copy(answer = prefix + text) } }
            val result = if (direct) checkNotNull(service).http.reply(config, key, payload, ::partial)
                else checkNotNull(remote).completion(payload, ::partial)
            partial(result.value("text"))
            val calls = result["calls"]?.jsonArray.orEmpty()
            messages.add(buildJsonObject {
                put("role", "assistant")
                put("content", result.value("text"))
                if (calls.isNotEmpty()) put("tool_calls", JsonArray(calls))
            })
            for (entry in calls) {
                val fn = entry.jsonObject.getValue("function").jsonObject
                val output = call(fn.value("name"), Json.parseToJsonElement(fn.value("arguments")).jsonObject)
                messages.add(params("role" to "tool", "tool_call_id" to entry.jsonObject.value("id"), "content" to output))
            }
            if (queued.isNotBlank()) {
                val extra = queued
                messages.add(params("role" to "user", "content" to extra))
                revise { it.copy(supplements = it.supplements + extra) }
                queued = ""
            } else if (calls.isEmpty()) return
        }
    }

    private fun run(scope: CoroutineScope, operation: suspend () -> Unit) {
        if (active) return
        active = true
        changed = false
        notice = ""
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                operation()
            } finally {
                if (queued.isNotBlank()) draft(listOf(queued, thread.draft).filter(String::isNotBlank).joinToString("\n"))
                queued = ""
                try {
                    if (changed) withContext(NonCancellable) { refresh() }
                } catch (e: Exception) {
                    notice = e.message ?: "请刷新工作区"
                } finally { active = false }
            }
        }
    }

    fun runTask(scope: CoroutineScope, task: String) {
        if (active) return
        val pending = thread.draft
        val attachment = thread.reference
        draft("/run $task")
        attach(null)
        send(scope, null)
        draft(pending)
        attach(attachment)
    }

    fun send(scope: CoroutineScope, document: Document?) {
        val question = thread.draft.trim()
        if (active || question.isEmpty()) return
        val command = question == "/file" || question.startsWith("/find ") ||
            (remote != null && (question == "/git" || question.startsWith("/run ")))
        if (question == "/find" || question == "/run" || (!command && question.startsWith("/run ")) ||
            (!command && question == "/git")) {
            notice = when {
                question == "/find" -> "请在 /find 后输入要查找的内容"
                remote == null -> "请先连接远程工作区，已保留草稿"
                else -> "请在 /run 后输入任务名"
            }
            return
        }
        if (!command && selected.isEmpty()) {
            notice = "请先配置模型服务，已保留草稿"
            return
        }
        if (!command && source == "direct" && profile.needsKey &&
            services?.secret("model", profile.endpoint, profile.rememberKey).isNullOrEmpty()) {
            notice = "请在模型服务中重新输入 API 密钥，已保留草稿"
            return
        }
        val turn = ChatTurn(question, thread.reference, provider = if (command) "command" else provider, model = if (command) "" else selected)
        update(ChatThread(thread.turns + turn.copy(error = "执行中断")))
        run(scope) {
            outcome = "running"
            taskState(outcome)
            try {
                when {
                    command && question.startsWith("/run ") -> call("run_task", params("task" to question.drop(5).trim()), true)
                    command && question == "/git" -> call("git_status", params(), true)
                    command -> {
                        val text = document?.let { localReply(it, question) } ?: "请打开一个文件"
                        revise { it.copy(answer = text) }
                    }
                    else -> converse(turn)
                }
                revise { it.copy(error = "") }
                outcome = "done"
            } catch (e: CancellationException) {
                outcome = "stopped"
                revise { it.copy(error = "已停止") }
                throw e
            } catch (e: Exception) {
                outcome = "failed"
                revise { it.copy(error = e.message ?: "请求失败") }
            } finally {
                // Finish writing this turn before UIKit releases its short background allowance.
                try {
                    withContext(NonCancellable) { checkpoint() }
                } catch (e: Exception) {
                    notice = "对话保存失败，请检查可用空间"
                    outcome = "failed"
                } finally {
                    taskState(outcome)
                }
            }
        }
    }

    fun undo(scope: CoroutineScope, index: Int) = run(scope) {
        val turn = thread.turns[index]
        if (turn.undone) return@run
        try {
            if (turn.edits.isNotEmpty()) {
                val project = checkNotNull(remote ?: localFiles) { "请先打开工作区" }
                if (!approve("撤销本轮文件修改", turn.edits.joinToString("\n") { if (it.created) "删除新建文件 · " + it.path else "恢复 · " + it.path })) return@run
                for (edit in turn.edits) {
                    check(!dirty(edit.path) && withContext(Dispatchers.Default) { project.read(edit.path) } == edit.after) { "文件已变化，拒绝覆盖 ${edit.path}" }
                }
                for (edit in turn.edits) {
                    withContext(Dispatchers.Default) {
                        if (edit.created) project.removeCreated(edit)
                        else project.save(edit.path, edit.before, edit.after)
                    }
                    changed = true
                    val turns = thread.turns.toMutableList()
                    turns[index] = turns[index].copy(edits = turns[index].edits - edit)
                    update(thread.copy(turns = turns))
                }
            }
            val turns = thread.turns.toMutableList()
            turns[index] = turns[index].copy(undone = true)
            update(thread.copy(turns = turns))
        } catch (e: Exception) { notice = e.message ?: "撤销失败" }
    }
}
