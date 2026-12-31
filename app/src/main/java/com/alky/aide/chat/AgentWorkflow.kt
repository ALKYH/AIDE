package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

internal enum class AgentMode(val title: String) { EXECUTE("执行"), PLAN("计划"), GOAL("目标") }

// Short examples are conditional on the actual tool grants. They contain
// no application names, project data, shell snippets or preapproved actions.
internal fun toolExamples(tools:Set<String>)=buildList {
    if("replace_at" in tools)add("For a known unique source snippet use replace_at with both coordinates 0, verbatim before and the replacement after. If ambiguous, extend the snippet with surrounding lines.")
    if("build_apk" in tools)add("Broken preview: reproduce with build_apk, read the compiler error and relevant code, fix the cause and rebuild. The lightweight Java compiler needs explicit final on local variables captured by anonymous listeners. Finish ALL file creation before the final build. Any later write makes the artifact stale. Verify assets with read-only inspection, never create temporary validation files. Distinguish successful compilation from installation and actual device testing.")
    if(inspectApkTool in tools)add("For an owned APK use inspect_apk first, before scripts. Use the exact /input/ path for a selected APK, project-relative for a project file, empty for the current artifact. Check the actual application and launcher labels separately from services. For output files verify the resulting APK with the same tool before completion. Summarize evidence and any gaps in sampled DEX and resources. Do not run the APK for static analysis.")
    if("inspect_asset" in tools && "transform_media" in tools)add("For a document or thumbnail: use inspect_asset for input, then create a new output. Use the verified receipt for properties, inspect_asset again only for content or missing information. Never use read_file on binary assets.")
    if(termuxPackagesTool in tools)add("For requested Termux dependencies, check first, install only missing packages and verify readiness. Termux and built-in Bash have separate environments.")
}.joinToString("\n")

internal val inspectTools = setOf("inspect_asset",inspectApkTool,"list_files","read_file","read_lines","search_source","git_status","git_diff",
    "list_artifacts","inspect_release","read_test_results")
internal val kotlinRunTools = setOf("list_files","write_file","gradle_build","install_apk")
internal fun modelTools(enabled:Set<String>,mode:AgentMode):Set<String> =
    when(mode){AgentMode.GOAL->enabled-phoneTool+"checkpoint_goal";AgentMode.PLAN->enabled-phoneTool;else->enabled}

// Keep call IDs and role order intact when older tool output is shortened.
private const val cutReceipt = "\n[较早的工具输出已截短，可按行重读]"
internal fun compactToolOutput(history:JSONArray, budget:Int=96000){
    var remaining=budget.coerceAtLeast(0)
    for(index in history.length()-1 downTo 0){
        val item=history.getJSONObject(index)
        if(item.optString("role")!="tool")continue
        val old=item.optString("content")
        val text=old.removeSuffix(cutReceipt)
        val keep=minOf(text.length,remaining)
        if(keep<text.length){
            // The end often contains the exception, exit code or verification result.
            val short=if(keep<256)text.take(keep) else text.take(keep*2/3)+"\n…\n"+text.takeLast(keep/3)
            item.put("content",short+cutReceipt)
        }
        remaining-=keep
    }
}

// Preserve complete assistant/tool groups across inserted guidance and repairs.
// The original task, latest group and latest user correction can never be split.
internal fun trimToolExchanges(history:JSONArray,chars:Int=128_000,start:Int=0):Int{
    var size=0L
    var newest=true
    var removed=0
    var latestCorrection=true
    var i=history.length()-1
    while(i>=start){
        val item=history.getJSONObject(i)
        val role=item.optString("role")
        if(role=="tool"){i--;continue}
        val calls=item.optJSONArray("tool_calls")
        if(role=="assistant" && calls!=null && calls.length()>0){
            var end=i+1
            var cost=item.optString("content","").length+100L
            while(end<history.length() && history.getJSONObject(end).optString("role")=="tool"){
                cost+=history.getJSONObject(end).optString("content").length+80
                end++
            }
            for(j in 0 until calls.length())
                cost+=100+(calls.optJSONObject(j)?.optJSONObject("function")?.optString("arguments")?.length ?: 0)
            size+=cost
            if(!newest && size>chars){
                for(j in end-1 downTo i)history.remove(j)
                removed+=calls.length()
            }
            newest=false
        } else if(start>0 && item.optJSONArray("content")==null) {
            size+=item.optString("content","").length+80
            val keep=role=="user" && latestCorrection
            if(role=="user")latestCorrection=false
            if(size>chars && !keep && i<history.length()-1){
                history.remove(i)
                removed++
            }
        }
        i--
    }
    return removed
}

internal fun permittedTools(enabled: Set<String>, mode: AgentMode, skill: Set<String>?): Set<String> {
    val permitted = if (mode == AgentMode.PLAN) enabled.intersect(inspectTools) else enabled
    return if (skill == null || mode == AgentMode.PLAN) permitted else permitted.intersect(skill)
}

internal fun localPlan(history: JSONArray, permitted: Set<String>): JSONObject {
    val last = history.getJSONObject(history.length()-1)
    if (last.optString("role") == "user" && "list_files" in permitted) return call("list_files")
    val files = if (last.optString("role") == "tool") last.optString("content").lines() else emptyList()
    val request = (history.length()-1 downTo 0).map {history.getJSONObject(it)}
        .first {it.optString("role") == "user"}.getString("content")
    val sample=files.filter(String::isNotBlank).take(3).joinToString("、")
    val steps = listOf("明确「"+request.take(240)+"」需要的结果和验收条件。",
        if(sample.isEmpty())"确认可用的资料与工具，列出还缺少的信息。" else "从现有文件中确认所需资料，例如 "+sample+"。",
        "按目标分步处理，核对结果并列出尚未完成的事项。")
    return msg("assistant", steps.mapIndexed { i, step -> "${i+1}. $step" }.joinToString("\n"))
}

internal fun Workspace.inspectTool(name: String, args: JSONObject): String = when(name) {
    "list_files" -> names().joinToString("\n",limit=1200,truncated="…").take(32000)
    "read_file" -> readSource(args.getString("path")).take(64000)
    "read_lines" -> {
        val start=args.getInt("start"); val count=args.getInt("count")
        require(start>0 && count in 1..200) {"起始行从 1 开始，每次最多读取 200 行"}
        readSource(args.getString("path")).lineSequence().drop(start-1).take(count)
            .mapIndexed {i,line->"${start+i}  ${line.take(2000)}"}.joinToString("\n").take(32000)
    }
    "git_status","git_diff" -> {
        // ProjectGit can initialize a repository. A read-only tool must never trigger that path.
        val dir=if(isRepository) java.io.File(root,".git") else java.io.File(projectDir,"history.git")
        if (!java.io.File(dir,"HEAD").isFile) "项目尚无 Git 记录"
        else if(name=="git_diff") {
            val path=args.getString("path"); file(path)
            ProjectGit(this).diff(path,null).take(24000)
        } else ProjectGit(this).view(0).let {it.branch+"\n"+it.changes.map { row->row.path }.take(150).joinToString("\n").ifBlank {"工作区干净"}}
    }
    "list_artifacts" -> chatArtifacts()
        .joinToString("\n") {file->
            val hint=when{
                file!=artifact->""
                !readyToInstall->" · 旧产物，工作区已变化，请构建后再验收"
                else->" · 轻量构建产物，分析时使用 inspect_apk(path=\"\")"
            }
            "${file.name} · ${file.length()} bytes$hint"
        }.ifEmpty {"没有构建产物"}
    else -> error("未知检查工具")
}
