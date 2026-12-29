package com.alky.aide

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal enum class FlowKind { Prompt, Condition, Loop }

internal data class FlowNode(
    val id: String = UUID.randomUUID().toString(),
    val kind: FlowKind = FlowKind.Prompt,
    val title: String = "",
    val prompt: String = "",
    val yes: List<FlowNode> = emptyList(),
    val no: List<FlowNode> = emptyList(),
    val repeat: Int = 2,
    val rule: String = "model",
    val match: String = ""
)

internal data class FlowSpec(val name: String, val steps: List<FlowNode>)

private const val maxDepth = 6
private const val maxNodes = 200
private const val maxVisits = 1000
private const val maxBytes = 512 * 1024
private val nodeId = Regex("[a-zA-Z0-9_-]{1,96}")
private val fence = Regex("(?im)^[ \\t]*```(?:json)?[ \\t]*\\r?$")

internal object FlowDsl {
    fun parse(text: String): FlowSpec = decode(text, draft = false)

    fun draft(text: String): FlowSpec = decode(text, draft = true)

    private fun decode(text: String, draft: Boolean): FlowSpec {
        checkSize(text)
        val raw = text.trim()
        val json = if (draft || raw.startsWith('{')) raw else {
            val marks = fence.findAll(raw).take(3).toList()
            require(marks.size == 2 && marks.last().value.trim() == "```") {
                "请提供一个工作流 JSON 对象或一个 JSON 代码块"
            }
            raw.substring(marks.first().range.last + 1, marks.last().range.first)
        }
        return FlowReader(json).read().also { checkSpec(it, draft) }
    }

    private fun checkSize(text: String) {
        require(text.length <= maxBytes && text.toByteArray().size <= maxBytes) { "工作流超过 512 KiB" }
    }

    fun encode(spec: FlowSpec): String {
        checkSpec(spec, draft = true)
        fun cards(steps: List<FlowNode>): JSONArray = JSONArray().apply {
            for (node in steps) {
                val json = JSONObject().put("id", node.id).put("kind", node.kind.name.lowercase())
                if (node.title.isNotEmpty()) json.put("title", node.title)
                when (node.kind) {
                    FlowKind.Prompt -> json.put("prompt", node.prompt)
                    FlowKind.Condition -> {
                        json.put("rule", node.rule)
                        if (node.rule == "model") json.put("prompt", node.prompt) else json.put("match", node.match)
                        json.put("yes", cards(node.yes)).put("no", cards(node.no))
                    }
                    FlowKind.Loop -> json.put("repeat", node.repeat).put("yes", cards(node.yes))
                }
                put(json)
            }
        }
        val root = JSONObject().put("version", 1).put("name", spec.name).put("steps", cards(spec.steps))
        return root.toString(2).also(::checkSize)
    }

    fun validate(spec: FlowSpec) = checkSpec(spec, draft = false)

    private fun checkSpec(spec: FlowSpec, draft: Boolean) {
        require((draft || spec.name.isNotBlank()) && spec.name.length <= 64 && spec.name.none(Char::isISOControl)) {
            "请填写 64 字以内的工作流名称"
        }
        require(draft || spec.steps.isNotEmpty()) { "请先添加提示词卡片" }
        val ids = mutableSetOf<String>()
        fun cost(nodes: List<FlowNode>, depth: Int): Int {
            require(nodes.isEmpty() || depth <= maxDepth) { "工作流最多嵌套 $maxDepth 层" }
            var total = 0
            for (n in nodes) {
                require(ids.size < maxNodes) { "工作流最多包含 $maxNodes 张卡片" }
                require(nodeId.matches(n.id) && ids.add(n.id)) { "卡片 ID 无效或重复" }
                require(n.title.length <= 96 && n.title.none(Char::isISOControl)) { "卡片标题需在一行内，最长 96 字" }
                val label = n.title.ifBlank { "第 ${ids.size} 张卡片" }
                require(n.prompt.length <= 8192 && n.match.length <= 512) { "$label 的提示词限 8192 字，匹配内容限 512 字" }
                require(listOf(n.prompt, n.match).none { s -> s.any { it.isISOControl() && it !in "\n\r\t" } }) {
                    "$label 包含无效控制字符"
                }
                val children = when (n.kind) {
                    FlowKind.Prompt -> {
                        require(n.yes.isEmpty() && n.no.isEmpty()) { "$label 不能有子卡片" }
                        require(draft || n.prompt.isNotBlank()) { "请填写 $label 的提示词" }
                        0
                    }
                    FlowKind.Condition -> {
                        require(n.rule in setOf("model", "contains", "notContains")) { "$label 的判断方式无效" }
                        val model = n.rule == "model"
                        require(draft || (if (model) n.prompt else n.match).isNotBlank()) {
                            if (model) "请填写 $label 的判断提示词" else "请填写 $label 的匹配内容"
                        }
                        require(draft || n.yes.isNotEmpty() || n.no.isNotEmpty()) { "请为 $label 添加分支卡片" }
                        maxOf(cost(n.yes, depth + 1), cost(n.no, depth + 1))
                    }
                    FlowKind.Loop -> {
                        require(n.repeat in 1..50) { "$label 的循环次数应为 1 到 50" }
                        require(n.no.isEmpty() && (draft || n.yes.isNotEmpty())) { "请检查 $label 的循环体" }
                        n.repeat * cost(n.yes, depth + 1)
                    }
                }
                // Bound each subtree before multiplying it by an outer loop count.
                if (!draft) {
                    total += 1 + children
                    require(total <= maxVisits) { "展开循环后执行次数超过 $maxVisits，请减少循环次数" }
                }
            }
            return total
        }
        cost(spec.steps, 1)
    }

    fun generation(request: String): String = """
        请为 AIDE 设计一个可供用户预览的工作流。只输出一个严格的 JSON 对象，不要输出说明、代码围栏或定时配置。不要执行任务或调用工具。
        结构示例
        {"version":1,"name":"核对方案","steps":[{"kind":"prompt","title":"整理","prompt":"整理任务清单"},{"kind":"condition","rule":"model","prompt":"清单是否需要补充？","yes":[{"kind":"loop","repeat":2,"yes":[{"kind":"prompt","prompt":"第 {{index}} 轮，补充遗漏"}]}],"no":[{"kind":"prompt","prompt":"总结清单"}]}]}
        每个 prompt 都是向同一对话发送的完整提示词。condition 使用 model 时，prompt 写一个能回答是或否的问题，程序会要求模型只返回 YES 或 NO。判断上一条普通回复是否包含某段文字时，可改用 rule 为 contains 或 notContains，同时用 match 代替 prompt，区分大小写。yes 和 no 分支至少一个非空。loop 的 yes 为循环体，repeat 为 1 到 50 的整数。
        {{last}} 是最近一次普通提示词的回复，尚无回复时为空。{{index}} 为最内层循环轮次，从 1 起，循环外为 1。{{round}} 是本次将发送的消息序号，含模型判断，从 1 起。仅在有用时引用。
        省略 id。name 最长 64 字，title 可选且最长 96 字，prompt 最长 8192 字，match 最长 512 字。最多嵌套 $maxDepth 层、$maxNodes 张卡，展开后最多执行 $maxVisits 次。只使用以上字段。
        用户需求
        $request
    """.trimIndent()
}

// The platform JSONTokener accepts comments, duplicate fields and unquoted keys.
// Read only the v1 grammar, bounding depth before descending into a child array.
private class FlowReader(private val text: String) {
    private var pos = 0
    private var count = 0
    private fun skip() { while (pos < text.length && text[pos] in " \t\r\n") pos++ }
    private fun take(c: Char): Boolean {
        skip()
        if (text.getOrNull(pos) != c) return false
        pos++
        return true
    }

    private fun expect(c: Char) = require(take(c)) { "工作流 JSON 第 ${pos + 1} 位应为 $c" }

    private fun string(): String {
        expect('"')
        val start = pos - 1
        while (pos < text.length) {
            val c = text[pos++]
            when (c) {
                '"' -> return org.json.JSONTokener(text.substring(start, pos)).nextValue() as String
                '\\' -> {
                    require(pos < text.length && text[pos] in "\"\\/bfnrtu") { "JSON 转义无效" }
                    if (text[pos++] == 'u') {
                        repeat(4) {
                            require(pos < text.length && text[pos++] in "0123456789abcdefABCDEF") { "JSON 转义无效" }
                        }
                    }
                }
                else -> require(c >= ' ') { "请转义 JSON 字符串中的换行或控制字符" }
            }
        }
        throw IllegalArgumentException("JSON 字符串缺少结束引号")
    }

    private fun number(): Int {
        skip()
        val start = pos
        while (pos < text.length && text[pos] in '0'..'9') pos++
        require(pos - start in 1..2 && text[start] != '0') { "请输入有效的正整数" }
        return text.substring(start, pos).toInt()
    }

    private fun obj(field: (String) -> Unit): Set<String> {
        expect('{')
        val seen = mutableSetOf<String>()
        do {
            val key = string()
            require(seen.add(key)) { "工作流 JSON 中的字段重复" }
            expect(':')
            field(key)
        } while (take(','))
        expect('}')
        return seen
    }

    fun read(): FlowSpec {
        var name = ""
        var steps = emptyList<FlowNode>()
        val keys = obj { key ->
            when (key) {
                "version" -> require(number() == 1) { "仅支持第 1 版工作流" }
                "name" -> name = string()
                "steps" -> steps = cards(1)
                else -> throw IllegalArgumentException("未知工作流字段 ${key.take(40)}")
            }
        }
        skip()
        require(pos == text.length && keys.size == 3) { "工作流需包含 version、name 和 steps，且不能有多余内容" }
        return FlowSpec(name, steps)
    }

    private fun cards(depth: Int): List<FlowNode> {
        expect('[')
        if (take(']')) return emptyList()
        require(depth <= maxDepth) { "工作流最多嵌套 $maxDepth 层" }
        val nodes = mutableListOf<FlowNode>()
        do {
            require(++count <= maxNodes) { "工作流最多包含 $maxNodes 张卡片" }
            var node = FlowNode()
            val keys = obj { key ->
                node = when (key) {
                    "id" -> node.copy(id = string())
                    "kind" -> node.copy(kind = when (string()) {
                        "prompt" -> FlowKind.Prompt
                        "condition" -> FlowKind.Condition
                        "loop" -> FlowKind.Loop
                        else -> throw IllegalArgumentException("不支持的工作流卡片类型")
                    })
                    "title" -> node.copy(title = string())
                    "prompt" -> node.copy(prompt = string())
                    "match" -> node.copy(match = string())
                    "rule" -> node.copy(rule = string())
                    "repeat" -> node.copy(repeat = number())
                    "yes" -> node.copy(yes = cards(depth + 1))
                    "no" -> node.copy(no = cards(depth + 1))
                    else -> throw IllegalArgumentException("未知卡片字段 ${key.take(40)}")
                }
            }
            require("kind" in keys) { "请注明卡片类型 kind" }
            val allowed = when (node.kind) {
                FlowKind.Prompt -> setOf("prompt")
                FlowKind.Condition -> setOf("rule", "yes", "no", if (node.rule == "model") "prompt" else "match")
                FlowKind.Loop -> {
                    require("repeat" in keys) { "请填写循环次数 repeat" }
                    setOf("repeat", "yes")
                }
            }
            require(keys.all { it in allowed || it in setOf("id", "kind", "title") }) { "字段与卡片类型不匹配" }
            nodes.add(node)
        } while (take(','))
        expect(']')
        return nodes
    }
}

private val flowVariable = Regex("""\{\{(last|index|round)\}\}""")

// Expand just once. A model's previous reply may itself contain literal templates.
private fun renderFlow(text: String, last: String, index: Int, round: Int): String {
    var size = text.length
    val result = flowVariable.replace(text) { match ->
        val value = when (match.groupValues[1]) {
            "index" -> index.toString()
            "round" -> round.toString()
            else -> last
        }
        size += value.length - match.value.length
        require(size <= 65536) { "替换变量后提示词过长，请缩短上一条回复" }
        value
    }
    require(result.isNotBlank()) { "替换变量后提示词为空，请检查上一条回复" }
    return result
}

internal suspend fun runFlow(
    spec: FlowSpec,
    send: suspend (FlowNode, String) -> String,
    event: suspend (FlowNode, String, String) -> Unit
): String {
    FlowDsl.validate(spec)
    var last = ""
    var round = 0
    suspend fun ask(node: FlowNode, index: Int): String {
        currentCoroutineContext().ensureActive()
        val rendered = renderFlow(node.prompt, last, index, ++round)
        val prompt = if (node.kind == FlowKind.Condition) {
            "根据当前对话判断以下条件是否成立，只回复 YES 或 NO，不调用工具。\n$rendered"
        } else rendered
        val reply = send(node, prompt)
        currentCoroutineContext().ensureActive()
        return reply
    }

    suspend fun execute(nodes: List<FlowNode>, index: Int, progress: String) {
        for (node in nodes) {
            currentCoroutineContext().ensureActive()
            val summary = try {
                when (node.kind) {
                    FlowKind.Prompt -> {
                        event(node, "running", progress + "等待回复")
                        last = ask(node, index)
                        "已回复"
                    }
                    FlowKind.Condition -> {
                        event(node, "running", progress + "正在判断")
                        val yes = when (node.rule) {
                            "contains" -> last.contains(node.match)
                            "notContains" -> !last.contains(node.match)
                            else -> when (ask(node, index).trim().uppercase()) {
                                "YES", "是" -> true
                                "NO", "否" -> false
                                else -> error("未得到明确的 YES 或 NO，已停止分支判断")
                            }
                        }
                        val route = if (yes) "条件成立" else "条件不成立"
                        event(node, "running", progress + route)
                        execute(if (yes) node.yes else node.no, index, progress)
                        route
                    }
                    FlowKind.Loop -> {
                        for (i in 1..node.repeat) {
                            currentCoroutineContext().ensureActive()
                            val loop = "${progress}循环 $i/${node.repeat}"
                            event(node, "running", loop)
                            execute(node.yes, i, "$loop · ")
                        }
                        "共 ${node.repeat} 轮"
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                event(node, "failed", progress + (error.message ?: "执行失败").take(120))
                throw error
            }
            currentCoroutineContext().ensureActive()
            event(node, "success", progress + summary)
        }
    }
    execute(spec.steps, 1, "")
    return last
}
