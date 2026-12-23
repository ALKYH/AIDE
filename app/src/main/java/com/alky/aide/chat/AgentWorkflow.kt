package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

internal enum class AgentMode(val title: String) { EXECUTE("执行"), PLAN("计划"), GOAL("目标") }

internal const val phoneTool="operate_phone"
internal fun phoneArguments(args:JSONObject):Pair<String,String>{
    require(args.keys().asSequence().all {it=="task" || it=="app"}){"手机任务参数无效"}
    val task=(args.opt("task") as? String)?.trim().orEmpty()
    val app=if(args.has("app"))args.opt("app") as? String ?: error("应用名无效") else ""
    require(task.length in 1..1200 && app.length<=128 && app.none {it.isISOControl()}){"手机任务或应用名无效"}
    return task to app.trim()
}

// Short examples are conditional on the actual tool grants. They contain
// no application names, project data, shell snippets or preapproved actions.
internal fun toolExamples(tools:Set<String>)=buildList {
    if("replace_at" in tools)add("For a known unique source snippet use replace_at with both coordinates 0, verbatim before and the replacement after. If ambiguous, extend the snippet with surrounding lines.")
    if("build_apk" in tools)add("Broken preview: reproduce with build_apk, read the compiler error and relevant code, fix the cause and rebuild. The lightweight Java compiler needs explicit final on local variables captured by anonymous listeners. Finish ALL file creation before the final build. Any later write makes the artifact stale. Verify assets with read-only inspection, never create temporary validation files. Distinguish successful compilation from installation and actual device testing.")
    if(inspectApkTool in tools)add("Review an owned APK: inspect_apk on the requested file (empty path for the current artifact). Summarize evidence and any gaps in sampled DEX and resources. Do not run the APK for static analysis.")
    if("inspect_asset" in tools && "transform_media" in tools)add("For a document or thumbnail: use inspect_asset for input, then create a new output. Use the verified receipt for properties, inspect_asset again only for content or missing information. Never use read_file on binary assets.")
    if(termuxPackagesTool in tools)add("For requested Termux dependencies, check first, install only missing packages and verify readiness. Termux and built-in Bash have separate environments.")
}.joinToString("\n")

internal val inspectTools = setOf("inspect_asset",inspectApkTool,"list_files","read_file","read_lines","search_source","git_status","git_diff",
    "list_artifacts","inspect_release","read_test_results")
internal val kotlinRunTools = setOf("list_files","write_file","gradle_build","install_apk")
internal fun modelTools(enabled:Set<String>,mode:AgentMode):Set<String> =
    when(mode){AgentMode.GOAL->enabled-phoneTool+"checkpoint_goal";AgentMode.PLAN->enabled-phoneTool;else->enabled}

// Keep call IDs and role order intact when older tool output is shortened.
internal fun compactToolOutput(history:JSONArray, budget:Int=96000){
    var remaining=budget
    for(index in history.length()-1 downTo 0){
        val item=history.getJSONObject(index)
        if(item.optString("role")!="tool")continue
        val text=item.optString("content")
        val keep=minOf(text.length,remaining)
        if(keep<text.length)item.put("content",text.take(keep)+"\n[较早的工具输出已截短，可按行重读]")
        remaining-=keep
    }
}

// Keep the original instructions and the current task. Evict only whole older
// exchanges, never one half of a parallel batch. The on-device timeline is intact.
internal fun trimToolExchanges(history:JSONArray,chars:Int=128_000){
    var newest=-1
    var oldest=-1
    var keepFrom=-1
    var size=0L
    for(i in history.length()-1 downTo 0){
        val item=history.getJSONObject(i)
        when(item.optString("role")){
            "tool" -> size+=item.optString("content").length+80
            "assistant" -> {
                val calls=item.optJSONArray("tool_calls") ?: break
                if(newest<0)newest=i
                oldest=i
                size+=item.optString("content","").length+100
                for(j in 0 until calls.length()){
                    size+=100+(calls.optJSONObject(j)?.optJSONObject("function")?.optString("arguments")?.length ?: 0)
                }
                if(size<=chars || i==newest)keepFrom=i
            }
            // The last sandbox frame is a user message, attached to the most recent tool.
            "user" -> if(item.optJSONArray("content")==null || newest>=0)break
            else -> break
        }
    }
    if(oldest>=0 && keepFrom>oldest){
        for(i in keepFrom-1 downTo oldest)history.remove(i)
    }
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
    val entry = files.firstOrNull {it.endsWith("Activity.kt") || it.endsWith("Preview.kt") || it.endsWith("index.html")}
    val gradle = files.any {it.endsWith("build.gradle.kts") || it.endsWith("build.gradle")}
    val steps = listOf("核对需求「${request.take(240)}」与${entry ?: "项目入口"}。",
        "修改相关实现，检查 Git 差异。",
        if (gradle) "运行项目单元测试并构建 Debug APK。" else "构建应用并验证主要操作。")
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
    "list_artifacts" -> (if(preferences.getString("projectType","")=="apk")listOf(rebuiltApk)
        else if(isRepository)repoApks() else listOf(artifact,gradleRelease)).filter {it.isFile}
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
