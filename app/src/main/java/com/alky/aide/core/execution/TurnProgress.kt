package com.alky.aide

import com.alky.aide.engine.FileSignal
import com.alky.aide.engine.WorkEvent
import org.json.JSONArray
import org.json.JSONObject

// Reserve room for the system prefix, current task, tool definitions, and reply.
// A bounded character estimate works with providers that omit token usage.
internal fun exchangeBudget(capacity: Long?) = if (capacity == null || capacity <= 0) 128_000
    else ((capacity.coerceAtMost(128_000) - 8192).coerceAtLeast(4096) * 3 / 2).coerceAtMost(128_000).toInt()

internal fun remainingPlan(lines:List<String>):List<String> = planSteps(lines)
    .filter { it.status!=PlanStatus.Done }
    .sortedByDescending { it.status==PlanStatus.Active }.take(3)
    .map {it.text.take(140)}

/** Evidence comes from a successful, reviewed executor or a committed workspace edit.
 * Model prose and untrusted stdout are never receipts. */
internal data class ArtifactFact(val path: String, val apkLabel: String, val launcherLabels: Set<String> = emptySet(),
                                 val sha256: String = "", val identity: String = "",
                                 val current: () -> Boolean = { true }) {
    fun matches(label: String?) = label == null || (apkLabel == label &&
        (launcherLabels.isEmpty() || launcherLabels.first() == label))
}

internal data class Deliverable(val path: String, val label: String?) {
    val apk get() = path.endsWith(".apk", true)

    companion object {
        // Deliberately narrow: a named output target, not every filename in the question.
        private val target = Regex("""(?i)(?:另存为|另存到|另存成|保存到|保存为|写入到?|输出到|输出为|新建(?:文件)?|创建(?:文件)?|生成(?:文件)?|\b(?:save|write|export|create|output)\s+(?:(?:as|to|into|the|file|a)\s+)*)[\s:：\x60"'“「《]*((?:\./)?[\p{L}\p{N}_-][\p{L}\p{N}._/-]{0,208}\.[A-Za-z0-9]{1,14})(?=[^\w./-]|$|\.(?:\s|$))""")
        private val desiredLabel = Regex("""(?i)(?:桌面(?:显示)?名(?:称)?|应用(?:显示)?名(?:称)?|(?:app(?:lication)?|launcher)\s+(?:name|label))[^。\n]{0,36}?(?:应(?:该)?为|改(?:为|成)|设置为|修正为|更改为|\bto\s+|\bshould be\s+)[\s:：]*[“"「\x60']([^”"」\x60'\n]{1,96})[”"」\x60']""")
        private val bareLabel = Regex("""(?i)(?:桌面(?:显示)?名(?:称)?|应用(?:显示)?名(?:称)?|(?:app(?:lication)?|launcher)\s+(?:name|label))[^。\n]{0,36}?(?:应(?:该)?为|改(?:为|成)|设置为|修正为|更改为|\bto\s+|\bshould be\s+)[\s:：]*([\p{L}\p{N}_.-]{1,64})(?=[，。！,;；\s]|$)""")
        private val hypothetical = Regex("""(?i)^(?:请问|如何|怎么|能否|说明|介绍|解释|假设|不要|禁止|how\b|can you explain\b|do not\b|don't\b)""")

        fun from(request: String): List<Deliverable> {
            val text = request.take(12_000).trim()
            if (hypothetical.containsMatchIn(text)) return emptyList()
            val label by lazy { (desiredLabel.find(text) ?: bareLabel.find(text))?.groupValues?.get(1) }
            return target.findAll(text).mapNotNull {
                val path = it.groupValues[1].removePrefix("./")
                val prefix = text.substring((it.range.first - 9).coerceAtLeast(0), it.range.first).trimEnd()
                if (path.split('/').any { p -> p.isEmpty() || p == ".." || p == "." } ||
                    listOf("不要","禁止","不允许","无需","不必","不","don't","do not","never").any { p -> prefix.endsWith(p,true) }) null
                else Deliverable(path, if (path.endsWith(".apk",true)) label else null)
            }.distinctBy { it.path }.take(12).toList()
        }
    }
}

/** Stable across wire aliases, insensitive to key order. Never persist arguments. */
internal fun ResolvedCall.fingerprint(): String = chatDigest(legacyId + "\u0000" +
    args.keys().asSequence().sorted().joinToString("\u0000") { key -> key + "=" + JSONObject.quote(args.optString(key)) })

internal fun String.mayChangeState(): Boolean =
    !isReadTool(this) && this !in setOf(planTool, codexPlanTool, askUserTool, "checkpoint_goal")

internal class TurnProgress(
    request: String,
    private val tools: Set<String>,
    private val events: suspend () -> List<WorkEvent> = { emptyList() },
    private val priorActions: Set<String> = emptySet(),
    private val priorFacts: Set<String> = emptySet(),
    private val selectedApks: Set<String> = emptySet(),
    private val currentPlan: () -> List<String> = { emptyList() },
    private val outputVersions: suspend (List<String>) -> Map<String,Long> = { emptyMap() }
) {
    private var goals = Deliverable.from(request)
    private val confirmed = linkedSetOf<String>()
    private val inspected = mutableMapOf<String, ArtifactFact>()
    private val refused = mutableSetOf<String>()
    private val checkedOutputs=mutableMapOf<String,Long>()
    private val auditRequested=inspectApkTool in tools && "read_file" in tools &&
        listOf("核验","复核","复查","核对","检查","验证","verify","check the result","validate").any { request.contains(it,true) } &&
        listOf("不要检查","不要读取","不许读取","不要核验","无需核验","仅使用","只用","do not inspect","do not read","only use")
            .none {request.contains(it,true)}
    private val preserveOthers = listOf("其他内容保持不变","其余保持不变","只修改名称","nothing else","everything else unchanged")
        .any { request.contains(it, true) }
    private val recent = ArrayDeque<Pair<String, String>>()
    private val successes = linkedMapOf<String, Int>()
    private val failures = linkedMapOf<String, Int>()
    private var denied = false
    private var repairs = 0
    private var repeated = false
    private var changed = false
    var stopped: String? = null
        private set
    var count = 0
        private set

    // These host-initiated reads use the same public schema, review gate, task
    // ownership and visible tool cards as model calls. Never guess an input path.
    fun inputForAudit():String?=selectedApks.singleOrNull()?.takeIf {
        auditRequested && goals.any {target -> target.apk} && apkAttachmentName(it)!=null
    }

    suspend fun outputForAudit():String? {
        if(!auditRequested || denied || stopped!=null)return null
        val paths=goals.filter {it.apk}.map { it.path }
        if(paths.isEmpty())return null
        val versions=outputVersions(paths)
        val path=paths.firstOrNull {versions[it]!=null && versions[it]!=checkedOutputs[it]} ?: return null
        // A failed inspection belongs to one revision. A new committed output
        // must not inherit either its failure or a previous valid label.
        checkedOutputs[path]=versions.getValue(path)
        inspected.remove(path)
        return path
    }

    fun redirect(update: String = "") {
        recent.clear()
        // A steering message may change the output name or cancel the deliverable.
        val next=Deliverable.from(update)
        if(next.isNotEmpty() || update.isBlank() ||
            listOf("取消","改为","先停","不用了","不要再","cancel","instead","stop").any {update.contains(it,true)})
            goals=next
        stopped = null
        denied = refused.isNotEmpty()
        repairs = 0
        repeated = false
    }

    fun guard(tool: ResolvedCall): ToolReply? {
        if (stopped != null) return ToolReply(ToolResult.denied("任务已暂停，后续操作未执行。"))
        if (refused.isNotEmpty() && tool.fingerprint() in refused)
            return ToolReply(ToolResult.denied("此请求已被拒绝，未再次发起审批。"))
        if (priorActions.isNotEmpty() && tool.legacyId.mayChangeState() && tool.fingerprint() in priorActions)
            return ToolReply(ToolResult.denied("断点前此操作已提交，禁止重新提交。请先核对已有结果。"))
        return null
    }

    /** Only a fresh, authorized read can confirm a result from an earlier attempt. */
    fun verifiedRead(path:String){
        val canonical=path.removePrefix("./")
        if(canonical in priorFacts)confirmed+=canonical
    }

    fun observe(tool: ResolvedCall, reply: ToolReply): ToolReply {
        val id = tool.legacyId
        val result = reply.result
        count++
        val map = if (result.ok) successes else failures
        map[id] = (map[id] ?: 0) + 1
        if (result.status == ToolStatus.Denied) {
            denied = true
            refused += tool.fingerprint()
        }
        if (result.ok && id in setOf("read_file","read_lines","inspect_asset",inspectApkTool)) {
            verifiedRead(tool.args.optString("path"))
        }
        if (result.ok && id.mayChangeState()) changed = true
        if (result.ok && id in setOf("write_file","replace_at","create_document"))
            confirmed += tool.args.optString("path").removePrefix("./")
        if (result.ok) reply.fact?.let {
            inspected[it.path] = it
            if (id != "inspect_apk") confirmed += it.path
        }
        if (reply.deferred || reply.frame != null || reply.endTurn) return reply
        // An unchanged observation is a loop signal only if both inputs and results
        // match. Waiting on a changing log and new successful edits are progress.
        val error = if (result.status == ToolStatus.Failed) diagnostic(result.text.takeLast(3000)) else ""
        val signature = when {
            !result.ok -> tool.fingerprint() + result.status
            isReadTool(id) -> tool.fingerprint() + chatDigest(result.text)
            else -> ""
        }
        val category = if (error.isEmpty()) "" else "$id/$error"
        val same = if (signature.isEmpty()) 0 else recent.count { it.first == signature } + 1
        val similar = if (category.isEmpty()) 0 else recent.count { it.second == category } + 1
        if (result.ok && !isReadTool(id) && id.mayChangeState()) recent.clear()
        recent.addLast(signature to category)
        if (recent.size > 14) recent.removeFirst()
        val repeat = maxOf(same, similar)
        if (same >= 6 || similar >= 10) stopped = "连续多次没有新结果，已保留进度。请检查最后的工具回执，再从断点继续。"
        if (repeat >= 2) repeated = true
        val hint = when {
            stopped != null -> stopped
            result.status == ToolStatus.Denied -> "此请求未获授权。不要再次提交或通过其他工具绕过限制。"
            error == "memory" -> "避免整包解压或构造大字节数组。分块读写并先检查文件大小。"
            error == "seek" -> "当前输入不支持随机定位。先复制到隔离环境中的可寻址临时文件，再解析。"
            error == "binary" -> "先检查文件类型、块长度、偏移和边界。使用现有结构化检查工具，不要猜测二进制偏移。"
            repeat >= 2 -> "相同操作或错误已出现 $repeat 次。停止原样重试，先核对前提，换方法或说明具体阻塞。"
            else -> null
        } ?: return reply
        val alternative = if (!result.ok && "inspect_apk" in tools && goals.any { it.apk } &&
            result.status != ToolStatus.Denied) " 先调用 APK 检查工具确认输入文件的应用标签和启动入口，勿凭字符串相似度猜测。"
            else ""
        return reply.copy(payload = reply.payload + "\n[AIDE · " + hint + alternative + "]")
    }

    private fun diagnostic(text: String): String = when {
        "MemoryError" in text || "OutOfMemory" in text -> "memory"
        "Illegal seek" in text || "not seekable" in text -> "seek"
        "IndexError" in text || "struct.error" in text || "BadZipFile" in text ||
            "unpack_from requires" in text || "unpack requires a buffer" in text -> "binary"
        else -> ""
    }

    fun summary(): String = buildString {
        append("本轮已调用 ").append(count).append(" 次工具。")
        if (successes.isNotEmpty()) append(" 成功 ").append(successes.entries.joinToString { it.key + "×" + it.value })
        if (failures.isNotEmpty()) append(" 未成功 ").append(failures.entries.joinToString { it.key + "×" + it.value })
        if (confirmed.isNotEmpty()) append(" 已写入 ").append(confirmed.takeLastPaths())
        remainingPlan(currentPlan()).takeIf {it.isNotEmpty()}?.let {
            append(" 计划待办（模型记录，仅供参考） ").append(JSONArray(it))
        }
        if (denied) append(" 不得重试被拒绝的操作。")
        append(" 继续核验原目标，勿重复已完成的副作用。")
    }.take(1600)

    private fun Set<String>.takeLastPaths() = asSequence().filter { it.isNotBlank() }.toList().takeLast(6)
        .joinToString { JSONObject.quote(it.take(140)) }

    /** Null means the requested postconditions are satisfied or no mechanical test applies. */
    suspend fun missing(): String? {
        stopped?.let { return it }
        if (goals.isEmpty()) return null
        val files = events().associateBy { it.path.removePrefix("./") }
        val gaps = goals.mapNotNull { target ->
            val path = target.path
            val event = files[path]
            val created = if (event != null) event.signal != FileSignal.Removed
                else path in confirmed
            val fact = inspected[path]
            val source=if(target.label!=null && preserveOthers)inspected.values.singleOrNull {
                it.path!=path && it.identity.isNotEmpty() && goals.none { output -> output.path==it.path }
            } else null
            when {
                !created -> "未确认生成 $path"
                target.apk && "inspect_apk" in tools && (fact == null || !runCatching(fact.current).getOrDefault(false)) -> "未核验输出 APK $path 的清单和启动入口"
                target.apk && target.label != null && fact?.matches(target.label) != true -> "$path 的应用或启动入口名称与目标不符"
                source!=null && source.identity!=fact?.identity -> "$path 的包标识、版本、权限、独立入口或服务标签发生了额外变化"
                else -> null
            }
        }
        return gaps.takeIf { it.isNotEmpty() }?.joinToString("；")?.take(650)
    }

    fun mayRepair(): Boolean = !denied && stopped == null && repairs++ == 0 &&
        (count > 0 || tools.isNotEmpty())

    fun unresolvedFailure() = !changed && repeated && successes.keys.none { it.mayChangeState() } &&
        failures.keys.any { it.mayChangeState() }
}
