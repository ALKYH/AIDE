package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private const val localHelp = """这是离线模拟助手。可以列出文件、查看 index.html、把标题改为“日记”、创建原生计数器、网页计数器或待办清单，再构建 APK。也可以输入“写入 notes.txt：正文”，或“把 index.html 中的「旧文字」替换为「新文字」”。
需要自定义框架或新的功能类型时，请切换模型服务。"""

const val kotlinRunPrompt = "创建并运行一个 Kotlin 应用"
private val kotlinRunCommand = Regex("""(?:请)?(?:帮我)?(?:创建|新建)(?:并|然后|并且)?(?:运行|启动)(?:一个)?kotlin(?:应用|程序|app)[。！!]?""",RegexOption.IGNORE_CASE)
fun isKotlinRunCommand(prompt:String) = kotlinRunCommand.matches(prompt.filterNot { it.isWhitespace() })

private fun reply(text: String) = msg("assistant", text)
internal fun call(name: String, args: JSONObject = JSONObject()): JSONObject {
    val function = JSONObject().put("name", name).put("arguments", args.toString())
    val request = JSONObject().put("id", "local-" + UUID.randomUUID()).put("type", "function").put("function", function)
    return JSONObject().put("role", "assistant").put("content", JSONObject.NULL)
        .put("tool_calls", JSONArray().put(request))
}

private val filePattern = Regex("""[A-Za-z0-9_-]+(?:/[A-Za-z0-9_.-]+)*\.[A-Za-z0-9]+""")
private val writePattern = Regex("""(?:写入|创建文件|新建文件|将文件|把文件)\s*[`「“"]?([A-Za-z0-9_./-]+)[`」”"]?\s*(?:的?内容(?:设为|改为|为)?|写为)?\s*[:：]\s?([\s\S]*)""")
private val replacePattern = Regex("""[「“"]([^」”"]+)[」”"]\s*(?:替换|修改|改|换)(?:成|为)\s*[「“"]([^」”"]*)[」”"]""")
private val titlePattern = Regex("""(?:标题|名字|名称)\s*(?:改成|修改为|改为|设为|叫做|叫|为)\s*[「“"]?([^」”"，,。\n]+)""")
private val buildPattern = Regex("""构建|打包|生成\s*apk|build\s*apk""", RegexOption.IGNORE_CASE)

private fun htmlText(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun examplePage(todo: Boolean): String {
    val content = if (todo) """
        <h1>待办清单</h1>
        <form id="add"><label for="task">新事项</label><input id="task" required maxlength="160"><button>添加</button></form>
        <ul id="tasks"></ul>
        <script>
        document.querySelector('#add').onsubmit = event => {
          event.preventDefault();
          const input = document.querySelector('#task');
          if (!input.value.trim()) return;
          const item = document.createElement('li'), label = document.createElement('label'), box = document.createElement('input');
          box.type = 'checkbox'; label.append(box, document.createTextNode(input.value.trim()));
          item.append(label); document.querySelector('#tasks').append(item); input.value = ''; input.focus();
        };
        </script>
    """ else """
        <h1>计数器</h1><output aria-live="polite" id="value">0</output>
        <div><button onclick="change(-1)">减一</button><button onclick="change(1)">加一</button>
        <button onclick="n=0;change(0)">归零</button></div>
        <script>let n = 0; function change(step) { n += step; document.querySelector('#value').textContent = n; }</script>
    """
    return """<!doctype html>
<html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<link rel="stylesheet" href="style.css"><style>
main{max-width:38rem;margin:12vh auto;padding:0 1rem}output{display:block;font-size:4rem;margin:1rem 0}
button{min-height:48px;margin:.25rem}input:not([type=checkbox]){box-sizing:border-box;width:100%;font:inherit;padding:.75rem}
li{padding:.65rem}label:has(input:checked){text-decoration:line-through}
</style><main>
${content.trimIndent()}
</main></html>"""
}

/** Offline protocol simulator. It returns tool calls and never accesses files itself. */
fun localStep(history: JSONArray, editorPath:String?=null, kotlinTemplate: () -> String): JSONObject {
    val turns = (0 until history.length()).map { history.getJSONObject(it) }
    val questionAt = turns.indexOfLast { it.optString("role") == "user" }
    if (questionAt < 0) return reply(localHelp)
    val prompt = turns[questionAt].optString("content").trim()
    val calls = mutableMapOf<String, String>()
    val results = mutableMapOf<String, String>()
    for (turn in turns.drop(questionAt + 1)) {
        turn.optJSONArray("tool_calls")?.let { pending ->
            for (i in 0 until pending.length()) {
                val tool = pending.getJSONObject(i)
                calls[tool.getString("id")] = tool.getJSONObject("function").getString("name")
            }
        }
        if (turn.optString("role") == "tool") {
            val name = calls[turn.optString("tool_call_id")] ?: continue
            val result = turn.optString("content")
            if (result == "用户已拒绝") return reply("已停止。本次操作未执行。")
            if (result.startsWith("失败：")) return reply(result)
            results[name] = result
        }
    }
    val pythonPrefix=listOf("/python ", "/python\n", "运行 Python：", "运行Python：", "运行 Python:", "运行Python:").firstOrNull { prompt.startsWith(it,ignoreCase=true) }
    if(pythonPrefix!=null){
        val code=prompt.drop(pythonPrefix.length).trim().removePrefix("```python\n").removeSuffix("\n```")
        return results[pythonTool]?.let(::reply) ?: call(pythonTool,JSONObject().put("code",code))
    }
    if (isKotlinRunCommand(prompt)) return results["create_run_kotlin"]?.let(::reply) ?: call("create_run_kotlin")
    val verifyTap=Regex("""^(?:在)?沙箱点击[「“"](.+?)[」”"]并验证$""").matchEntire(prompt)
    if(verifyTap!=null){
        val tree=results["sandbox_inspect"] ?: return call("sandbox_inspect")
        if("sandbox_tap" in results){
            if(calls.values.count {it=="sandbox_inspect"}<2)return call("sandbox_inspect")
            return reply("点击后的页面：\n"+tree)
        }
        val rows=tree.lines().filter {it.substringAfter("] ","").trim()==verifyTap.groupValues[1]}
        val bounds=rows.singleOrNull()?.let {Regex("""\[(\d+),(\d+),(\d+),(\d+)\]""").find(it)?.groupValues}
            ?: return reply("当前页面没有唯一匹配的控件："+verifyTap.groupValues[1])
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
    if(editAndTest!=null && "运行项目测试" in prompt){
        val path=filePattern.find(prompt.substringBefore('「').substringBefore('“'))?.value ?: editorPath
            ?: return reply("请指定源码路径，或打开文件后从工作区浮窗发送。")
        results["run_project_tests"]?.let{return reply(results["replace_at"].orEmpty()+"\n"+it)}
        if("replace_at" in results)return call("run_project_tests")
        val contents=results["read_file"] ?: return call("read_file",JSONObject().put("path",path))
        val before=editAndTest.groupValues[1]
        val hit=findInText(path,contents,before,2).singleOrNull() ?: return reply("请提供一段在该文件中唯一匹配的原文。")
        return call("replace_at",JSONObject().put("path",path).put("line",hit.line).put("column",hit.column)
            .put("before",before).put("after",editAndTest.groupValues[2]))
    }
    if(Regex("^(?:请|帮我|请帮我)?(?:运行|执行|跑|重试|查看|读取|检查|上次|最近|run|read|show).*(?:测试|\\btests?\\b)",RegexOption.IGNORE_CASE).containsMatchIn(prompt)){
        val tool=if(Regex("运行|执行|跑|重试|\\brun\\b",RegexOption.IGNORE_CASE).containsMatchIn(prompt))"run_project_tests" else "read_test_results"
        return results[tool]?.let(::reply) ?: call(tool)
    }
    if (listOf("发布配置","构建日志","构建状态","发布设置").any { it in prompt }) {
        return results["inspect_release"]?.let { reply(it) } ?: call("inspect_release")
    }
    results["install_apk"]?.let { return reply(it) }
    results["gradle_build"]?.let { return reply(it) }
    val wantsInstall = Regex("安装|试运行|install", RegexOption.IGNORE_CASE).containsMatchIn(prompt) &&
        !Regex("不要安装|无需安装|安装包").containsMatchIn(prompt)
    val builder = if (Regex("Gradle|Kotlin", RegexOption.IGNORE_CASE).containsMatchIn(prompt)) "gradle_build" else "build_apk"
    val written = results["write_file"]
    val built = results["build_apk"]
    if (built != null && wantsInstall) return call("install_apk")
    if (built != null) return reply(built + "。可到发布面板导出安装包。")
    val explicit = writePattern.find(prompt)
    val kotlinCounter = prompt.contains("Kotlin",true) && ("计数器" in prompt || prompt.contains("counter",true))
    val nativeCounter = "原生" in prompt && "计数器" in prompt
    val path = explicit?.groupValues?.get(1) ?: filePattern.find(prompt)?.value ?: if(kotlinCounter) kotlinEntry else if(nativeCounter) "Preview.java" else "index.html"
    val wantsBuild = buildPattern.containsMatchIn(prompt) && !Regex("不要(构建|打包)|无需(构建|打包)").containsMatchIn(prompt)
    if (written != null) return if (wantsBuild || wantsInstall) call(builder) else reply(written + "。")
    val replacement = replacePattern.find(prompt)
    val title = titlePattern.find(prompt)?.groupValues?.get(1)?.trim()
    val todo = "待办" in prompt || "todo" in prompt.lowercase()
    val counter = "计数器" in prompt
    val edit = explicit != null || replacement != null || title != null || todo || counter || kotlinCounter
    if (edit) {
        val listing = results["list_files"] ?: return call("list_files")
        val exists = path in listing.lines()
        val pathArgs = JSONObject().put("path", path)
        val previous = if (exists) results["read_file"] ?: return call("read_file", pathArgs) else ""
        val next = when {
            explicit != null -> explicit.groupValues[2]
            replacement != null -> {
                val from = replacement.groupValues[1]
                if (!previous.contains(from)) return reply("文件中没有找到「" + from + "」。请核对要替换的文字。")
                previous.replace(from, replacement.groupValues[2])
            }
            kotlinCounter -> kotlinTemplate().replace("Kotlin 手记","掌上计数器").replace("记录灵感","加一")
            nativeCounter -> nativeStarter
            todo || counter -> examplePage(todo)
            title != null -> {
                val heading = Regex("""(<h1\b[^>]*>).*?(</h1>)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                if (!heading.containsMatchIn(previous)) return reply("页面中没有找到一级标题，请指定要替换的文字。")
                heading.replace(previous) { it.groupValues[1] + htmlText(title) + it.groupValues[2] }
            }
            else -> return reply(localHelp)
        }
        return call("write_file", pathArgs.put("content", next))
    }
    if (wantsBuild) return call(builder)
    if (wantsInstall) return call("install_apk")
    if (Regex("查看|读取|打开|显示").containsMatchIn(prompt) && filePattern.containsMatchIn(prompt)) {
        return results["read_file"]?.let { reply(it) } ?: call("read_file", JSONObject().put("path", path))
    }
    if (Regex("列出|文件列表|项目文件|有哪些文件|目录").containsMatchIn(prompt)) {
        return results["list_files"]?.let { reply("项目文件\n" + it) } ?: call("list_files")
    }
    return reply(localHelp)
}
