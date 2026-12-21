package com.alky.aide

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.random.Random

internal fun interface BridgeTransport {
    suspend fun post(operation: String, body: JsonObject): JsonObject
}

internal fun params(vararg values: Pair<String, String?>) = buildJsonObject {
    values.forEach { (key, value) -> if (value != null) put(key, value) }
}

internal fun JsonObject.value(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.array(key: String) = getValue(key).jsonArray
private fun JsonArray.strings() = map { it.jsonPrimitive.content }

internal fun bridgeAddress(raw: String): String {
    val url = raw.trim().trimEnd('/')
    require(Regex("""(?:https://[a-zA-Z0-9.-]+|http://(?:localhost|127\.0\.0\.1))(?::\d{1,5})?(?:/[a-zA-Z0-9._~-]+)*""").matches(url)) {
        "请输入 HTTPS 服务地址，本机测试可用 http://127.0.0.1:8765"
    }
    return url
}

internal data class ServiceInfo(val project: String, val name: String, val models: List<String>, val tasks: List<String>, val terminal: Boolean = false,
    val modelTools: Boolean = true)

internal class RemoteProject(private val transport: BridgeTransport) : ProjectFiles {
    suspend fun info(): ServiceInfo {
        val data = transport.post("info", params())
        val project = data.value("project")
        require(project.isNotBlank()) { "服务端缺少项目 ID" }
        return ServiceInfo(project, data.value("name"), data.array("models").strings(), data.array("tasks").strings(), data.value("terminal") == "true",
            data.value("tools") != "false")
    }

    fun terminal() = RemoteTerminal(transport)

    override suspend fun list() = transport.post("files", params()).array("files").strings()
    override suspend fun read(name: String) = transport.post("read", params("path" to name)).getValue("text").jsonPrimitive.content
    override suspend fun save(name: String, text: String, previous: String?) {
        transport.post("save", params("path" to name, "text" to text, "previous" to previous))
    }

    override suspend fun removeCreated(edit: FileEdit) {
        require(edit.created)
        transport.post("removeCreated", params("path" to edit.path, "previous" to edit.after))
    }

    suspend fun git(action: String? = null, value: String? = null): GitView {
        val result = if (action == null) transport.post("status", params())
            else transport.post("git", params("action" to action, "value" to value))
        val graph = CommitGraph()
        val changes = result.array("changes").map {
            val row = it.jsonObject
            fun optional(key: String) = row.value(key).ifEmpty { null }
            GitChange(row.value("path"), optional("index"), optional("worktree"),
                optional("indexFrom"), optional("worktreeFrom"))
        }
        val nodes = result.array("commits").map {
            val f = it.jsonArray.strings()
            graph.node(f[0], f[5], f[2], f[1].split(' ').filter(String::isNotEmpty),
                f[4].split(", ").filter(String::isNotEmpty), f[3].toLong() * 1000)
        }
        return GitView(result.value("branch"), result.array("branches").strings(), changes, nodes,
            result.array("remotes").strings().map { GitRemote(it, "") },
            result.array("stashes").map { GitStash(it.jsonArray[0].jsonPrimitive.content, it.jsonArray[1].jsonPrimitive.content) },
            emptyList(), null, null)
    }

    suspend fun diff(path: String = "", staged: Boolean = false, commit: String? = null) =
        transport.post("diff", params("path" to path, "layer" to if (staged) "index" else "work", "commit" to commit)).value("text")

    suspend fun execute(task: String, output: (String) -> Unit): String =
        job("task", params("task" to task), output).value("text")

    suspend fun chat(model: String, messages: List<JsonObject>, output: (String) -> Unit): JsonObject =
        job("chat", buildJsonObject { put("model", model); put("messages", JsonArray(messages)) }, output)

    suspend fun completion(payload: JsonObject, output: (String) -> Unit) = job("chat", payload, output)

    // Use a client-generated ID so cancellation does not depend on the start response.
    private suspend fun job(op: String, payload: JsonObject, output: (String) -> Unit): JsonObject {
        val id = Random.nextBytes(16).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val ticket = params("id" to id)
        var finished = false
        try {
            var state = transport.post(op, JsonObject(payload + ticket))
            while (true) {
                currentCoroutineContext().ensureActive()
                output(state.value("text"))
                if (state.value("state") != "running") {
                    finished = true
                    check(state.value("state") == "done") { state.value("error").ifEmpty { "执行已停止" } }
                    return state
                }
                delay(230)
                state = transport.post("poll", ticket)
            }
        } finally {
            if (!finished) withContext(NonCancellable) {
                withTimeoutOrNull(3500) { runCatching { transport.post("cancel", ticket) } }
            }
        }
    }
}
