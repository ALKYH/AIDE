@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package com.alky.aide.engine

import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class FlowKind { Prompt, Condition, Loop }

data class FlowNode(
    val id: String = Uuid.random().toString(),
    val kind: FlowKind = FlowKind.Prompt,
    val title: String = "",
    val prompt: String = "",
    val yes: List<FlowNode> = emptyList(),
    val no: List<FlowNode> = emptyList(),
    val repeat: Int = 2,
    val rule: String = "model",
    val match: String = ""
)

data class FlowSpec(val name: String, val steps: List<FlowNode>)

fun List<FlowNode>.cardCount():Int=sumOf {1+it.yes.cardCount()+it.no.cardCount()}

const val flowMaxDepth = 6
const val flowMaxNodes = 200
const val flowMaxVisits = 1000
private val nodeId = Regex("[a-zA-Z0-9_-]{1,96}")

fun validateFlowSpec(spec: FlowSpec, draft: Boolean) {
    require((draft || spec.name.isNotBlank()) && spec.name.length <= 64 && spec.name.none(Char::isISOControl)) {
        "请填写 64 字以内的工作流名称"
    }
    require(draft || spec.steps.isNotEmpty()) { "请先添加提示词卡片" }
    val ids = mutableSetOf<String>()
    fun cost(nodes: List<FlowNode>, depth: Int): Int {
        require(nodes.isEmpty() || depth <= flowMaxDepth) { "工作流最多嵌套 $flowMaxDepth 层" }
        var total = 0
        for (n in nodes) {
            require(ids.size < flowMaxNodes) { "工作流最多包含 $flowMaxNodes 张卡片" }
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
                require(total <= flowMaxVisits) { "展开循环后执行次数超过 $flowMaxVisits，请减少循环次数" }
            }
        }
        return total
    }
    cost(spec.steps, 1)
}

private val flowVariable = Regex("""\{\{(last|index|round|file)\}\}""")

// Expand just once. A model's previous reply may itself contain literal templates.
private fun renderFlow(text: String, last: String, index: Int, round: Int, file:String): String {
    var size = text.length
    val result = flowVariable.replace(text) { match ->
        val value = when (match.groupValues[1]) {
            "file" -> file.also {require(it.isNotEmpty()){"请先设置文件变化触发器，或移除 {{file}} 变量"}}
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

/**
 * A bounded path through an unchanged program. P is a finished prompt, Y/N a
 * model decision, y/n a local decision. No model text belongs in the path.
 * The host supplies the last prompt reply from the original conversation.
 */
data class FlowPosition(val path: String = "", val last: String = "") {
    val sent get() = path.count { it in "PYN" }
    init {
        require(path.length <= flowMaxVisits && path.all { it in "PYNyn" })
        require('P' in path || last.isEmpty())
    }
}

suspend fun runFlow(
    spec: FlowSpec,
    send: suspend (FlowNode, String) -> String,
    file: String = "",
    event: suspend (FlowNode, String, String) -> Unit
): String = runResumableFlow(spec, send, file, event = event)

suspend fun runResumableFlow(
    spec: FlowSpec,
    send: suspend (FlowNode, String) -> String,
    file: String = "",
    position: FlowPosition = FlowPosition(),
    save: suspend (FlowPosition, pending: FlowNode?) -> Unit = { _, _ -> },
    event: suspend (FlowNode, String, String) -> Unit
): String {
    validateFlowSpec(spec, false)
    val path = StringBuilder(position.path)
    var skipped = 0
    var last = position.last
    var round = position.sent
    fun consume(choices: String): Char? {
        if (skipped == position.path.length) return null
        return position.path[skipped++].also { require(it in choices) { "断点与当前工作流不匹配" } }
    }
    suspend fun persist(step: Char) {
        path.append(step)
        save(FlowPosition(path.toString(), last), null)
        currentCoroutineContext().ensureActive()
    }
    suspend fun ask(node: FlowNode, index: Int): String {
        currentCoroutineContext().ensureActive()
        val rendered = renderFlow(node.prompt, last, index, ++round, file)
        val prompt = if (node.kind == FlowKind.Condition) {
            "根据当前对话判断以下条件是否成立，只回复 YES 或 NO，不调用工具。\n$rendered"
        } else rendered
        save(FlowPosition(path.toString(), last), node)
        currentCoroutineContext().ensureActive()
        return send(node, prompt)
    }

    suspend fun execute(nodes: List<FlowNode>, index: Int, progress: String) {
        for (node in nodes) {
            currentCoroutineContext().ensureActive()
            val old = path.length
            val summary = try {
                when (node.kind) {
                    FlowKind.Prompt -> {
                        if (consume("P") != null) continue
                        event(node, "running", progress + "等待回复")
                        last = ask(node, index)
                        persist('P')
                        "已回复"
                    }
                    FlowKind.Condition -> {
                        val model = node.rule == "model"
                        val saved = consume(if (model) "YN" else "yn")
                        val yes = if (saved != null) saved in "Yy" else {
                            event(node, "running", progress + "正在判断")
                            val decision = when (node.rule) {
                                "contains" -> last.contains(node.match)
                                "notContains" -> !last.contains(node.match)
                                else -> when (ask(node, index).trim().uppercase()) {
                                    "YES", "是" -> true
                                    "NO", "否" -> false
                                    else -> error("未得到明确的 YES 或 NO，已停止分支判断")
                                }
                            }
                            val code = if (decision) 'Y' else 'N'
                            persist(if (model) code else code.lowercaseChar())
                            decision
                        }
                        val route = if (yes) "条件成立" else "条件不成立"
                        if (saved == null) event(node, "running", progress + route)
                        execute(if (yes) node.yes else node.no, index, progress)
                        route
                    }
                    FlowKind.Loop -> {
                        for (i in 1..node.repeat) {
                            currentCoroutineContext().ensureActive()
                            val loop = "${progress}循环 $i/${node.repeat}"
                            if (skipped == position.path.length) event(node, "running", loop)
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
            if (path.length != old) event(node, "success", progress + summary)
        }
    }
    execute(spec.steps, 1, "")
    require(skipped == position.path.length) { "断点已超出工作流范围" }
    return last
}
