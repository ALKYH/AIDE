package com.alky.aide.engine

private const val maxBytes = 512 * 1024
private val fence = Regex("(?im)^[ \\t]*```(?:json)?[ \\t]*\\r?$")

object WorkflowParser {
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
        return FlowReader(json).read().also { validateFlowSpec(it, draft) }
    }

    fun checkSize(text: String) {
        require(text.length <= maxBytes && text.encodeToByteArray().size <= maxBytes) { "工作流超过 512 KiB" }
    }

}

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
        val result=StringBuilder()
        while(pos<text.length){
            when(val c=text[pos++]){
                '"' -> return result.toString()
                '\\' -> {
                    require(pos<text.length){"JSON 转义无效"}
                    result.append(when(val escaped=text[pos++]){
                        '"','\\','/' -> escaped
                        'b' -> '\b'
                        'f' -> '\u000c'
                        'n' -> '\n'
                        'r' -> '\r'
                        't' -> '\t'
                        'u' -> {
                            var value=0
                            repeat(4){
                                require(pos<text.length && text[pos] in "0123456789abcdefABCDEF"){"JSON 转义无效"}
                                value=value*16+text[pos++].digitToInt(16)
                            }
                            value.toChar()
                        }
                        else -> throw IllegalArgumentException("JSON 转义无效")
                    })
                }
                else -> {
                    require(c>=' '){"请转义 JSON 字符串中的换行或控制字符"}
                    result.append(c)
                }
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
        require(depth <= flowMaxDepth) { "工作流最多嵌套 $flowMaxDepth 层" }
        val nodes = mutableListOf<FlowNode>()
        do {
            require(++count <= flowMaxNodes) { "工作流最多包含 $flowMaxNodes 张卡片" }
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
