package com.alky.aide

import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject

internal const val askUserTool = "aide_ask_user"

internal class AgentQuestion(val title: String, val choices: List<String>) {
    val answer = CompletableDeferred<String?>()

    companion object {
        fun from(args: JSONObject): AgentQuestion {
            val title = args.getString("question").trim()
            require(title.length in 1..500) { "问题必须为 1 至 500 字" }
            val options = args.optJSONArray("options")
            val choices = (0 until minOf(options?.length() ?: 0, 4))
                .mapNotNull { (options?.opt(it) as? String)?.trim()?.takeIf { s -> s.length in 1..120 } }
                .distinct()
            return AgentQuestion(title, choices)
        }
    }
}

internal data class ReviewScope(val commit: String?, val layer: String?, val focus: String) {
    val title get() = commit ?: layer ?: "全部未提交变更"

    companion object {
        fun parse(request: String): ReviewScope {
            val target = request.substringBefore('\n').removePrefix("/review").trim()
            val focus = request.substringAfter('\n', "").trim()
            return when (target) {
                "" -> ReviewScope(null, null, focus)
                "--staged" -> ReviewScope(null, "暂存区", focus)
                "--unstaged" -> ReviewScope(null, "工作区", focus)
                else -> {
                    require(target.matches(Regex("[0-9a-fA-F]{7,40}"))) { "请选择提交、--staged 或 --unstaged，审查重点另起一行填写" }
                    ReviewScope(target, null, focus)
                }
            }
        }
    }
}

internal fun effortLabel(value: String?) = when (value) {
    null, "" -> "默认"
    "none" -> "关闭"
    "minimal" -> "极低"
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    "xhigh" -> "极高"
    else -> value
}
