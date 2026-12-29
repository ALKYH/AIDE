package com.alky.aide

import org.json.JSONObject

private val titlePattern = Regex("""(?:标题|名字|名称)\s*(?:改成|修改为|改为|设为|叫做|叫|为)\s*[「“"]?([^」”"，,。\n]+)""")
private val buildPattern = Regex("""^(请|帮我)?(构建|打包)(项目|应用)?$|(?:^(?:请|帮我)?|并|再|然后)(?:构建|打包|生成|build)\s*(?:apk|应用|安卓|android|gradle|kotlin)""", RegexOption.IGNORE_CASE)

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

/** Optional legacy preview commands. No template is needed to start the local assistant. */
internal fun localPreviewStep(prompt:String,file:String?,results:Map<String,String>,available:Set<String>?,
    kotlinTemplate:(()->String)?):JSONObject?{
    results["install_apk"]?.let { return reply(it) }
    results["gradle_build"]?.let { return reply(it) }
    val wantsInstall = Regex("^(请|帮我)?(安装|试运行)(应用|当前应用|APK)?$|(?:并|然后|再)安装\\s*(?:应用|apk)?$|^install\\s+apk$", RegexOption.IGNORE_CASE).containsMatchIn(prompt) &&
        !Regex("不要安装|无需安装|安装包").containsMatchIn(prompt)
    val builder = if (Regex("Gradle|Kotlin", RegexOption.IGNORE_CASE).containsMatchIn(prompt)) "gradle_build" else "build_apk"
    val written = results["write_file"]
    val built = results["build_apk"]
    if (built != null && wantsInstall) return call("install_apk")
    if (built != null) return reply(built + "。可到「工作流 → 构建」导出安装包。")
    val kotlinCounter = prompt.contains("Kotlin",true) && ("计数器" in prompt || prompt.contains("counter",true))
    val nativeCounter = "原生" in prompt && "计数器" in prompt
    val path=file ?: when {kotlinCounter->kotlinEntry; nativeCounter->"Preview.java";else->"index.html"}
    val wantsBuild = buildPattern.containsMatchIn(prompt) && !Regex("不要(构建|打包)|无需(构建|打包)").containsMatchIn(prompt)
    if (available!=null && (wantsBuild && builder !in available || wantsInstall && "install_apk" !in available))
        return reply("当前工作区没有对应的构建或安装工具。可在「工作流 → 构建」选择工具链，或使用 /scheme 设计方案。")
    if (written != null) return if (wantsBuild || wantsInstall) call(builder) else reply(written + "。")
    val title = titlePattern.find(prompt)?.groupValues?.get(1)?.trim()
    val create=Regex("创建|生成|新建|制作|做一个|create",RegexOption.IGNORE_CASE).containsMatchIn(prompt)
    val todo = create && ("待办" in prompt || "todo" in prompt.lowercase()) &&
        Regex("网页|应用|apk|app|页面",RegexOption.IGNORE_CASE).containsMatchIn(prompt)
    val counter = create && "计数器" in prompt
    val edit = (title != null && path.endsWith(".html")) || todo || counter || (create && kotlinCounter)
    if(edit && available!=null && builder !in available)
        return reply("请先选择对应工具链，或从「＋ → 工具」选择内置示例。")
    if (edit) {
        val listing = results["list_files"] ?: return call("list_files")
        val exists = path in listing.lines()
        val pathArgs = JSONObject().put("path", path)
        val previous = if (exists) results["read_file"] ?: return call("read_file", pathArgs) else ""
        val next = when {
            kotlinCounter -> (kotlinTemplate?.invoke() ?: return reply("Kotlin 模板不可用。")).replace("Kotlin 手记","掌上计数器").replace("记录灵感","加一")
            nativeCounter -> nativeStarter
            todo || counter -> examplePage(todo)
            title != null -> {
                val heading = Regex("""(<h1\b[^>]*>).*?(</h1>)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                if (!heading.containsMatchIn(previous)) return reply("页面中没有找到一级标题，请指定要替换的文字。")
                heading.replace(previous) { it.groupValues[1] + htmlText(title) + it.groupValues[2] }
            }
            else -> return null
        }
        return call("write_file", pathArgs.put("content", next))
    }
    if (wantsBuild) return call(builder)
    if (wantsInstall) return call("install_apk")
    return null
}
