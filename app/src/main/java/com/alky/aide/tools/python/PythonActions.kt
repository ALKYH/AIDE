package com.alky.aide

import org.json.JSONObject

internal const val listPythonTools = "aide_list_python_tools"
internal const val registerPythonTool = "aide_register_python_tool"
internal const val callPythonTool = "aide_call_python_tool"
internal val pythonActions = setOf(listPythonTools, registerPythonTool, callPythonTool)

internal data class PythonAction(
    val name: String, val description: String, val source: String, val sample: String, val enabled: Boolean = true
) {
    init {
        require(Regex("[a-z][a-z0-9_]{0,47}").matches(name)) { "名称须为小写字母开头的英文标识符，最多 48 位" }
        require(description.isNotBlank() && description.length <= 300 && description.none { it.isISOControl() })
        require(source.isNotBlank() && source.toByteArray().size <= 24 * 1024 && '\u0000' !in source)
        require(sample.toByteArray().size <= 2048)
    }
    fun json() = JSONObject().put("name", name).put("description", description)
        .put("source", source).put("sample", sample).put("enabled", enabled)

    // Never splice arguments into Python syntax. Parse the object inside the guest.
    fun program(input: String): String {
        require(input.toByteArray().size <= 12 * 1024 && input.trim().startsWith("{")) { "请输入 JSON 对象" }
        val literal = JSONObject.quote(input).replace("\\/", "/")
        return source + "\n\nimport json as _json\n_aide_args = _json.loads($literal)\n" +
            "if not isinstance(_aide_args, dict): raise ValueError('JSON object required')\n" +
            "print(_json.dumps(run(_aide_args)))"
    }
    companion object {
        fun parse(data: JSONObject) = PythonAction(data.getString("name"), data.getString("description"),
            data.getString("source"), data.getString("sample"), data.optBoolean("enabled", true))
    }
}

/** Stable dispatch works on resumed Codex threads too. Resolve once before review,
 * then check the exact saved revision again inside the execution lock. */
internal suspend fun AgentPython.dispatch(
    id: String, args: JSONObject, workspace:PythonWorkspace?=null, approve: suspend (JSONObject) -> Boolean
): String {
    val tools = storage { checkActionAllowed(id); it.tools() }
    if (id == listPythonTools) {
        check(approve(JSONObject())) { "不允许列出工具" }
        return tools.filter { it.enabled }.joinToString("\n") {
            JSONObject().put("name", it.name).put("description", it.description).toString()
        }.ifEmpty { "当前项目还没有启用的 Python 工具" }
    }
    val name = args.getString("name")
    val old = tools.find { it.name == name }
    val review = JSONObject().put("name", name)
    if (id == callPythonTool) {
        check(old != null && old.enabled) { "工具不存在或已停用" }
        val code = old.program(args.getString("input"))
        check(approve(review.put("code", code))) { "未获准调用工具" }
        return workspace?.run(this,code,old) ?: run(code, expected = old)
    }
    require(id == registerPythonTool)
    val operation = args.getString("action")
    val next = when (operation) {
        "create" -> {
            check(old == null) { "已有同名工具，请使用 update" }
            PythonAction.parse(args).copy(enabled = true)
        }
        "update" -> {
            check(old != null && old.enabled) { "工具不存在或已停用" }
            PythonAction.parse(args).copy(enabled = true)
        }
        "delete" -> {
            check(old != null && old.enabled) { "工具不存在或已停用" }
            null
        }
        else -> error("无效的维护操作")
    }
    val test = next?.program(next.sample)
    review.put("action", operation).put("description", (next ?: old)?.description)
    if (test != null) review.put("code", test)
    check(approve(review)) { "未获准维护工具" }
    val result = test?.let { run(it, dryRun = true) }
    storage { checkActionAllowed(id); it.replace(old, next) }
    return if (next == null) "已移除 $name" else "已注册 $name，可立即调用。测试结果\n$result"
}
