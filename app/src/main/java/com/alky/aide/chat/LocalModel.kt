package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// Local protocol tests run on the JVM without an Android application. Keep
// their original Chinese copy and use resources in the Android runtimes.
internal fun offlineText(@androidx.annotation.StringRes id:Int,fallback:String,vararg args:Any):String=when {
    AppLanguages.ready() -> uiString(id,*args)
    args.isEmpty() -> fallback
    else -> String.format(java.util.Locale.ROOT,fallback,*args)
}

internal fun offlineLabel(value:String)=if(AppLanguages.ready())chatLabel(value) else value

private val localHelp get()=offlineText(R.string.chat_local_help,"""本地助手可以直接处理这些任务

- 概览当前工作区
- 读取 notes.txt
- 写入 notes.txt：Hello World
- 把 notes.txt 中的「Hello」替换为「你好」
- 搜索项目内容：关键词
- /python print(sum([1, 2, 3]))

更多操作见输入框的「＋」。附件可用 /python 从 /input 读取。需要自由规划时，请切换到在线模型。""")

internal fun offlineFailure(denied:Boolean,text:String)=reply(
    if(denied)offlineText(R.string.chat_local_denied,"已停止。本次操作未执行。") else text)

internal fun reply(text: String) = msg("assistant", text)
internal fun call(name: String, args: JSONObject = JSONObject()): JSONObject {
    val function = JSONObject().put("name", name).put("arguments", args.toString())
    val request = JSONObject().put("id", "local-" + UUID.randomUUID()).put("type", "function").put("function", function)
    return JSONObject().put("role", "assistant").put("content", JSONObject.NULL)
        .put("tool_calls", JSONArray().put(request))
}

private val filePattern = Regex("""[A-Za-z0-9_-]+(?:/[A-Za-z0-9_.-]+)*\.[A-Za-z0-9]+""")
private val writePattern = Regex("""(?:写入|创建文件|新建文件|将文件|把文件|(?i:write)\s+)\s*[`「“"]?([A-Za-z0-9_./\p{L}-]+)[`」”"]?\s*(?:的?内容(?:设为|改为|为)?|写为)?\s*[:：]\s?([\s\S]*)""")
private val replacePattern = Regex("""[「“"]([^」”"]+)[」”"]\s*(?:替换|修改|改|换)(?:成|为)\s*[「“"]([^」”"]*)[」”"]""")
private fun editPath(prompt:String,match:MatchResult):String?{
    val prefix=prompt.take(match.range.first).trim().removePrefix("请").removePrefix("帮我")
        .removePrefix("把").removePrefix("将").trim().removeSuffix("中的").removeSuffix("里").trim()
    return Regex("""[A-Za-z0-9_./\p{L}-]+\.[A-Za-z0-9]+""").find(prefix)?.value
}

/** Offline protocol simulator. It returns tool calls and never accesses files itself. */
fun localStep(history: JSONArray, editorPath:String?=null, available:Set<String>?=null, kotlinTemplate:(()->String)?=null): JSONObject {
    val answer=localRequest(history,editorPath,available,kotlinTemplate)
    val tool=answer.optJSONArray("tool_calls")?.optJSONObject(0)?.optJSONObject("function")?.optString("name")
    if(available!=null && tool!=null && tool !in available){
        val name=reviewTool(tool)?.title ?: tool
        return reply(offlineText(R.string.chat_local_tool,"未启用「%1\$s」。请检查助手权限或工具链。",
            offlineLabel(name)))
    }
    return answer
}

private fun localRequest(history:JSONArray,editorPath:String?,available:Set<String>?,kotlinTemplate:(()->String)?):JSONObject {
    val turns = (0 until history.length()).map { history.getJSONObject(it) }
    val questionAt = turns.indexOfLast { it.optString("role") == "user" }
    if (questionAt < 0) return reply(localHelp)
    val prompt = turns[questionAt].optString("content").trim()
    val paths=mutableMapOf<String,String>()
    val reads=mutableMapOf<String,String>()
    val calls = mutableMapOf<String, String>()
    val results = mutableMapOf<String, String>()
    for (turn in turns.drop(questionAt + 1)) {
        turn.optJSONArray("tool_calls")?.let { pending ->
            for (i in 0 until pending.length()) {
                val tool = pending.getJSONObject(i)
                val id=tool.getString("id")
                val fn=tool.getJSONObject("function")
                calls[id]=fn.getString("name")
                if(calls[id]=="read_file")paths[id]=JSONObject(fn.getString("arguments")).getString("path")
            }
        }
        if (turn.optString("role") == "tool") {
            val name = calls[turn.optString("tool_call_id")] ?: continue
            val result = turn.optString("content")
            if (!turn.optBoolean("aideToolSucceeded",true))
                return offlineFailure(turn.optString("aideToolStatus")==ToolStatus.Denied.name,result)
            paths[turn.optString("tool_call_id")]?.let {reads[it]=result}
            results[name] = result
        }
    }
    val pythonPrefix=listOf("/python ", "/python\n", "运行 Python：", "运行Python：", "运行 Python:", "运行Python:").firstOrNull { prompt.startsWith(it,ignoreCase=true) }
    if(pythonPrefix!=null){
        val code=prompt.drop(pythonPrefix.length).trim().removePrefix("```python\n").removeSuffix("\n```")
        return results[pythonTool]?.let(::reply) ?: call(pythonTool,JSONObject().put("code",code))
    }
    if(prompt=="预览当前文件" || prompt=="/preview" || prompt.startsWith("/preview ") || prompt.startsWith("预览 ")){
        if(available!=null && previewFileTool !in available)return reply(offlineText(R.string.chat_local_preview,"当前对话不支持文件预览，请检查项目和读取权限。"))
        return results[previewFileTool]?.let(::reply) ?: call(previewFileTool,
            JSONObject().put("path",previewTarget(prompt,editorPath.orEmpty())))
    }
    if(prompt=="构建当前项目" || prompt=="/build"){
        val builder=if(available!=null && "build_apk" !in available)"gradle_build" else "build_apk"
        if(available!=null && builder !in available)return reply(offlineText(R.string.chat_local_build,"当前项目没有可用的构建工具。"))
        return results[builder]?.let(::reply) ?: call(builder)
    }
    if(isHelloRequest(prompt))return reportStep(results,reads)
    if(prompt==overviewPromptZh || prompt==overviewPromptEn)return results["list_files"]?.let {reply(localOverview(it))} ?: call("list_files")
    if(prompt in setOf("查看助手能力","你能做什么","你能做什么？","What can you do?","/help")){
        val groups=toolGroups.filterValues {group->group.any {available==null || it in available}}
        val names=groups.keys.joinToString(" · ") {offlineLabel(it)}
        return reply(localHelp+"\n\n"+offlineText(R.string.chat_local_tools,"本轮可用工具组（部分工具可能需要授权）")+
            "\n"+names.ifEmpty {offlineText(R.string.chat_local_none,"未开启")})
    }
    if(prompt==kotlinRunPrompt)return results["create_run_kotlin"]?.let(::reply) ?: call("create_run_kotlin")
    // File contents are opaque. Words like "install", "build" or "待办" inside a note are never commands.
    val explicit=writePattern.matchEntire(prompt)
    if(explicit!=null){
        results["write_file"]?.let {return reply(it)}
        val path=explicit.groupValues[1]
        val names=results["list_files"] ?: return call("list_files")
        if(path in names.lines() && path !in reads)return call("read_file",JSONObject().put("path",path))
        return call("write_file",JSONObject().put("path",path).put("content",explicit.groupValues[2]))
    }
    val readRequest=Regex("""(?:(?:请|帮我|请帮我)?(?:查看|读取|打开|显示)|(?i:read)\s+)\s*[「“"]?([A-Za-z0-9_./\p{L}-]+\.[A-Za-z0-9]+)[」”"]?[。]?""").matchEntire(prompt)
    if(readRequest!=null){
        val path=readRequest.groupValues[1]
        return reads[path]?.let(::reply) ?: call("read_file",JSONObject().put("path",path))
    }
    val verifyTap=Regex("""^(?:在)?沙箱点击[「“"](.+?)[」”"]并验证$""").matchEntire(prompt)
    if(verifyTap!=null){
        val tree=results["sandbox_inspect"] ?: return call("sandbox_inspect")
        if("sandbox_tap" in results){
            if(calls.values.count {it=="sandbox_inspect"}<2)return call("sandbox_inspect")
            return reply(offlineText(R.string.chat_local_tap,"点击后的页面")+"\n"+tree)
        }
        val rows=tree.lines().filter {it.substringAfter("] ","").trim()==verifyTap.groupValues[1]}
        val bounds=rows.singleOrNull()?.let {Regex("""\[(\d+),(\d+),(\d+),(\d+)\]""").find(it)?.groupValues}
            ?: return reply(offlineText(R.string.chat_local_control,"当前页面没有唯一匹配的控件：%1\$s",verifyTap.groupValues[1]))
        return call("sandbox_tap",JSONObject().put("x",(bounds[1].toInt()+bounds[3].toInt())/2)
            .put("y",(bounds[2].toInt()+bounds[4].toInt())/2))
    }
    val inspection = when (prompt.trim().lowercase()) {
        "打开沙箱","open sandbox" -> "sandbox_open"
        "关闭沙箱","close sandbox" -> "sandbox_close"
        "构建沙箱","build sandbox" -> "sandbox_build"
        "查看沙箱","观察沙箱","inspect sandbox" -> "sandbox_inspect"
        "沙箱截图" -> "sandbox_frame"
        "git status","查看 git 状态","查看改动" -> "git_status"
        "列出构建产物","查看 apk","list artifacts" -> "list_artifacts"
        else -> null
    }
    if(inspection != null) return results[inspection]?.let(::reply) ?: call(inspection)
    val tap=Regex("""^(?:点击沙箱|sandbox tap)\s+(\d+)[ ,，]+(\d+)$""",RegexOption.IGNORE_CASE).matchEntire(prompt)
    if(tap!=null)return results["sandbox_tap"]?.let(::reply) ?: call("sandbox_tap",JSONObject().put("x",tap.groupValues[1]).put("y",tap.groupValues[2]))
    if(prompt.startsWith("沙箱输入 "))return results["sandbox_type"]?.let(::reply) ?: call("sandbox_type",JSONObject().put("text",prompt.substringAfter(' ')))
    val search=Regex("""^(?:请)?(?:在项目中搜索|搜索项目内容|搜索源码|search)\s*[:：]?\s*(.+)$""",RegexOption.IGNORE_CASE).matchEntire(prompt)
    if(search!=null)return results["search_source"]?.let(::reply) ?: call("search_source",JSONObject().put("query",search.groupValues[1].trim().trim('「','」','“','”','"')))
    val editAndTest=replacePattern.find(prompt)
    if(editAndTest!=null && "运行项目测试" in prompt.substring(editAndTest.range.last+1)){
        if(available!=null && "run_project_tests" !in available)return reply(offlineText(R.string.chat_local_tests,"当前工具链不支持项目测试，未修改文件。"))
        val path=editPath(prompt,editAndTest) ?: editorPath
            ?: return reply(offlineText(R.string.chat_local_target,"请指定源码路径，或打开文件后从工作区浮窗发送。"))
        results["run_project_tests"]?.let{return reply(results["replace_at"].orEmpty()+"\n"+it)}
        if("replace_at" in results)return call("run_project_tests")
        val contents=results["read_file"] ?: return call("read_file",JSONObject().put("path",path))
        val before=editAndTest.groupValues[1]
        val hit=findInText(path,contents,before,2).singleOrNull() ?: return reply(offlineText(R.string.chat_local_match,"请提供一段在该文件中唯一匹配的原文。"))
        return call("replace_at",JSONObject().put("path",path).put("line",hit.line).put("column",hit.column)
            .put("before",before).put("after",editAndTest.groupValues[2]))
    }
    if(editAndTest==null && Regex("^(?:请|帮我|请帮我)?(?:运行|执行|跑|重试|查看|读取|检查|上次|最近|run|read|show).*(?:测试|\\btests?\\b)",RegexOption.IGNORE_CASE).containsMatchIn(prompt)){
        val tool=if(Regex("运行|执行|跑|重试|\\brun\\b",RegexOption.IGNORE_CASE).containsMatchIn(prompt))"run_project_tests" else "read_test_results"
        return results[tool]?.let(::reply) ?: call(tool)
    }
    if (editAndTest==null && (prompt=="Review release settings" || listOf("发布配置","构建日志","构建状态","发布设置").any { it in prompt })) {
        return results["inspect_release"]?.let { reply(it) } ?: call("inspect_release")
    }
    val command=replacePattern.replace(prompt,"")
    val path=if(editAndTest==null)filePattern.find(command)?.value else editPath(prompt,editAndTest)
    if(editAndTest!=null){
        val target=path ?: editorPath ?: return reply(offlineText(R.string.chat_local_path,"请指定需要修改的文件。"))
        val written=results["write_file"]
        if(written==null){
            val args=JSONObject().put("path",target)
            val contents=reads[target] ?: return call("read_file",args)
            val before=editAndTest.groupValues[1]
            if(!contents.contains(before))return reply(offlineText(R.string.chat_local_text,"文件中没有找到「%1\$s」。请核对要替换的文字。",before))
            return call("write_file",args.put("content",contents.replace(before,editAndTest.groupValues[2])))
        }
    }
    localPreviewStep(command,path,results,available,kotlinTemplate)?.let {return it}
    if (Regex("查看|读取|打开|显示").containsMatchIn(prompt) && path!=null) {
        return results["read_file"]?.let { reply(it) } ?: call("read_file", JSONObject().put("path", path))
    }
    if (Regex("列出|文件列表|项目文件|有哪些文件|目录").containsMatchIn(prompt)) {
        return results["list_files"]?.let { reply(offlineText(R.string.chat_project_files,"项目文件")+"\n"+it) } ?: call("list_files")
    }
    return reply(localHelp)
}
