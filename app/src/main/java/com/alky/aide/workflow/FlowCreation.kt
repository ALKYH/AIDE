package com.alky.aide

import com.alky.aide.engine.FlowKind
import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import org.json.JSONObject

internal const val createFlowTool="create_workflow"
internal const val flowRequest="根据这段对话创建工作流，绑定到当前对话。"

internal const val flowToolDescription="""Save one new reusable AIDE workflow in this chat when the user asks for a workflow or to automate a procedure. Call alone. Does not execute, schedule, or replace anything. spec is a JSON string, e.g. {"version":1,"name":"Review","steps":[{"kind":"prompt","title":"Check","prompt":"Review the pending tasks"},{"kind":"condition","rule":"model","prompt":"Are any tasks overdue?","yes":[{"kind":"prompt","prompt":"List overdue items and evidence"}],"no":[]}]}.
Use the actual conversation, user constraints and available tools. Write self-contained prompts, no slash commands, approval assumptions, secrets or references to past temporary attachments. For a share trigger start with one ordinary prompt to process incoming files. For a project file trigger use {{file}} for the watched path. Tell the user to enable the trigger after saving. Ask if a critical choice is missing. Skip unnecessary branching. For exact case-sensitive checks on the preceding reply use rule contains or notContains with match instead of prompt. For judgment use model with a yes/no question. At least one branch must have steps. For bounded repetition use {"kind":"loop","repeat":2,"yes":[...]} (1–50). Variables {{last}} last non-routing answer, {{index}} innermost iteration, {{round}} message number. Optional short titles. Limit 6 levels, 200 nodes, 1000 visits. End with a verifiable result. Omit IDs and all other fields."""

internal fun proposedFlow(args:JSONObject):FlowSpec {
    val spec=args.opt("spec")
    require(args.length()==1 && spec is String && spec.trimStart().startsWith('{')){"请仅提供 spec 工作流 JSON 字符串"}
    return FlowDsl.parse(spec)
}

// Use the same outline for consent and the persisted tool receipt.
internal fun FlowSpec.outline()=buildString {
    appendLine(name)
    fun walk(nodes:List<FlowNode>,indent:String){
        for(node in nodes){
            append(indent)
            if(node.title.isNotBlank())append(node.title).append(" · ")
            when(node.kind){
                FlowKind.Prompt -> appendLine(node.prompt)
                FlowKind.Loop -> {
                    appendLine("重复 "+node.repeat+" 次")
                    walk(node.yes,indent+"  ")
                }
                FlowKind.Condition -> {
                    appendLine(when(node.rule){
                        "contains" -> "如果回复包含「"+node.match+"」"
                        "notContains" -> "如果回复不包含「"+node.match+"」"
                        else -> "判断 · "+node.prompt
                    })
                    if(node.yes.isNotEmpty())walk(node.yes,indent+"  是 › ")
                    if(node.no.isNotEmpty())walk(node.no,indent+"  否 › ")
                }
            }
        }
    }
    walk(steps,"")
}.trimEnd()
