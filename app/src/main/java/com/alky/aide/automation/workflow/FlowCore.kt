package com.alky.aide

import com.alky.aide.engine.FlowKind
import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec
import com.alky.aide.engine.WorkflowParser
import com.alky.aide.engine.flowMaxDepth
import com.alky.aide.engine.flowMaxNodes
import com.alky.aide.engine.flowMaxVisits
import com.alky.aide.engine.validateFlowSpec

import org.json.JSONArray
import org.json.JSONObject

internal object FlowDsl {
    fun parse(text:String)=WorkflowParser.parse(text)
    fun draft(text:String)=WorkflowParser.draft(text)

    fun encode(spec: FlowSpec): String {
        validateFlowSpec(spec, draft = true)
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
        return root.toString(2).also(WorkflowParser::checkSize)
    }

    fun validate(spec: FlowSpec) = validateFlowSpec(spec, draft = false)

    fun generation(request: String): String = """
        请为 AIDE 设计一个可供用户预览的工作流。只输出一个严格的 JSON 对象，不要输出说明、代码围栏或定时配置。不要执行任务或调用工具。
        先根据实际需求提炼输入、步骤和可核验的结果。尽量用最少的卡片。仅在流程确实有分歧时加入条件，仅在需要重复时加入循环。不要编造文件、工具、授权或执行结果。每个步骤用自然语言说明目标，避免依赖界面指令。分享工作流首步必须为 prompt，由用户确认后随首步附带文件。监控文件时可用 {{file}} 表示用户配置的项目文件路径。
        结构示例
        {"version":1,"name":"核对方案","steps":[{"kind":"prompt","title":"整理","prompt":"整理任务清单"},{"kind":"condition","rule":"model","prompt":"清单是否需要补充？","yes":[{"kind":"loop","repeat":2,"yes":[{"kind":"prompt","prompt":"第 {{index}} 轮，补充遗漏"}]}],"no":[{"kind":"prompt","prompt":"总结清单"}]}]}
        每个 prompt 都是向同一对话发送的完整提示词。condition 使用 model 时，prompt 写一个能回答是或否的问题，程序会要求模型只返回 YES 或 NO。判断上一条普通回复是否包含某段文字时，可改用 rule 为 contains 或 notContains，同时用 match 代替 prompt，区分大小写。yes 和 no 分支至少一个非空。loop 的 yes 为循环体，repeat 为 1 到 50 的整数。
        {{last}} 是最近一次普通提示词的回复，尚无回复时为空。{{index}} 为最内层循环轮次，从 1 起，循环外为 1。{{round}} 是本次将发送的消息序号，含模型判断，从 1 起。仅在有用时引用。
        省略 id。name 最长 64 字，title 可选且最长 96 字，prompt 最长 8192 字，match 最长 512 字。最多嵌套 $flowMaxDepth 层、$flowMaxNodes 张卡，展开后最多执行 $flowMaxVisits 次。只使用以上字段。
        用户需求
        $request
    """.trimIndent()
}

// The platform JSONTokener accepts comments, duplicate fields and unquoted keys.
