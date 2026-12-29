package com.alky.aide

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun String.deniedIds() = split(',').mapTo(mutableSetOf()) { reviewTool(it)?.id ?: it }

// Tool groups and individual switches are shared by the composer and the scheduler.
// These are candidate schemas only. Every call still needs an argument-level review.
internal fun configuredAgentTools(groupSetting:String, deniedSetting:String, agentTerminal:String,
    agentPackages:String, rootVerified:Boolean):Set<String> {
    val groups = groupSetting.split(',')
    val enabled = groups.flatMap { toolGroups[it].orEmpty() }.toMutableSet()
    val denied = deniedSetting.deniedIds()
    if (agentTerminal == "on") enabled.add("terminal_command")
    if (agentPackages == "on" && "terminal_command" !in denied) enabled.add(termuxPackagesTool)
    if (rootVerified && "文件读取" in groups && "list_files" !in denied) enabled.add("list_root")
    enabled.removeAll(denied)
    if ("read_file" in denied) enabled.removeAll(setOf(previewFileTool,"read_lines","search_source","git_diff"))
    if (pythonTool !in enabled) enabled.removeAll(pythonActions)
    if ("read_file" !in enabled) enabled.removeAll(setOf("inspect_asset", "transform_media", inspectApkTool))
    if ("write_file" !in enabled) enabled.removeAll(setOf("create_document", "transform_media"))
    if ("list_artifacts" in denied) enabled.remove(inspectApkTool)
    if ("gradle_build" in denied) enabled.remove("sandbox_build")
    return enabled
}

// Never persist Full, root verification or conversation consent in a scheduled job.
// Retain no Activity or workspace and drop this reference with the owning composition.
private class OpenFlowSession(val project:String, val thread:String, val gate:ToolReviewGate,
    val grants:ConversationGrants) {
    val version = gate.revision
}

@Volatile private var openFlowSession:OpenFlowSession? = null

@Composable internal fun BindFlowPermission(ws:Workspace, thread:String, gate:ToolReviewGate, grants:ConversationGrants) {
    DisposableEffect(ws, thread, gate, grants, gate.revision) {
        val session = OpenFlowSession(ws.projectId, thread, gate, grants)
        openFlowSession = session
        onDispose { if (openFlowSession === session) openFlowSession = null }
    }
}

private const val approvalPrefix = "需要前台审批"

internal data class FlowDecision(val outcome:ReviewOutcome, val reason:String? = null)

internal fun flowAccess(policy:ToolReviewPolicy, auto:Boolean, session:ExecutionAccess?):ExecutionAccess =
    if (policy.invalid || policy.mode != ReviewMode.Standard) ExecutionAccess.Restricted
    else session ?: if (auto) ExecutionAccess.Auto else ExecutionAccess.Restricted

internal fun reviewFlowCall(name:String, args:JSONObject, enabled:Set<String>, policy:ToolReviewPolicy,
    access:ExecutionAccess, rootVerified:Boolean = false, grants:ConversationGrants? = null,
    exactScope:Boolean = false, automaticMemory:Boolean = false):FlowDecision {
    val id = reviewTool(name)?.id
    if (id == null || id !in enabled)
        return FlowDecision(ReviewOutcome.Blocked, "当前工具未启用或已被禁止。")
    val result = policy.evaluate(name, args, access=access, rootVerified=rootVerified, automaticMemory=automaticMemory)
    return when (result.effect) {
        ReviewEffect.Block -> FlowDecision(ReviewOutcome.Blocked, result.reason)
        ReviewEffect.Allow -> FlowDecision(when (access) {
            ExecutionAccess.Auto -> ReviewOutcome.Auto
            ExecutionAccess.Full -> ReviewOutcome.Full
            ExecutionAccess.Restricted -> ReviewOutcome.Allowed
        })
        ReviewEffect.Ask -> {
            // Match ToolReviewGate's scope, including exact paths for device projects.
            val scope = when {
                !result.canRemember || grants == null -> null
                !exactScope -> GrantScope.forCall(name, args, access)
                else -> args.optString("path").takeIf { it.isNotBlank() && !args.has("output") }
                    ?.let { GrantScope(name, access, it) }
            }
            if (scope != null && grants?.contains(scope, policy) == true)
                FlowDecision(ReviewOutcome.Conversation)
            else FlowDecision(ReviewOutcome.Cancelled, "$approvalPrefix · ${reviewTool(id)?.title}。${result.reason}")
        }
    }
}

internal class FlowPermission(val ws:Workspace, val thread:String) {
    private val settings = ws.context.getSharedPreferences("studio", Context.MODE_PRIVATE)

    private fun session() = openFlowSession?.takeIf {
        it.project == ws.projectId && it.thread == thread && it.version == it.gate.revision &&
            ws.preferences.getString("chatThread", "first") == thread && it.grants.active
    }

    private fun configured(rootVerified:Boolean, denied:String) = configuredAgentTools(
        settings.getString("toolGroups", toolGroups.keys.joinToString(",")).orEmpty(), denied,
        settings.getString("execution.terminal", "off").orEmpty(),
        settings.getString("execution.packages", "off").orEmpty(), rootVerified)

    val hasRootSession:Boolean get() = session()?.gate?.rootVerified == true

    fun allowed():Set<String> = configured(hasRootSession,
        settings.getString("agentDeniedTools", "").orEmpty())

    // Root consent can be revoked while the service is listing a directory.
    // Never deliver output from an obsolete session to a later model call.
    suspend fun listRoot(path:String):String = withContext(Dispatchers.Main.immediate) {
        val owner = checkNotNull(session()) { "当前会话未授权 Root 目录访问" }
        val args = JSONObject().put("path", path)
        fun verify() {
            ensureActive()
            kotlin.check(session() === owner && owner.gate.rootVerified &&
                permitted("list_root", args)) { "Root 授权已撤销" }
        }
        verify()
        val listing = DeviceAccess.listRoot(ws.context, path, owner.gate)
        verify()
        listing.take(16_000)
    }

    private fun decision(name:String, args:JSONObject, automaticMemory:Boolean, reuse:Boolean):FlowDecision {
        val current = session()
        val policy = ToolReviewPolicy.decode(settings.getString(ToolReviewPolicy.key, "").orEmpty())
        val access = flowAccess(policy, settings.getBoolean("execution.auto", false), current?.gate?.access)
        val root = access == ExecutionAccess.Full && current?.gate?.rootVerified == true
        val denied = settings.getString("agentDeniedTools", "").orEmpty()
        val selectedMode = ws.preferences.getString("agentMode", AgentMode.EXECUTE.name)
        val mode = AgentMode.entries.firstOrNull { it.name == selectedMode } ?: AgentMode.PLAN
        val enabled = when (reviewTool(name)?.id) {
            planTool, "ask_user" -> setOf(planTool, "ask_user") - denied.deniedIds()
            in knowledgeTools -> KnowledgeStore.shared(ws.context).snapshot()
                .allowedKnowledge(mode != AgentMode.PLAN, policy) - denied.deniedIds()
            else -> permittedTools(configured(root, denied), mode, null)
        }
        return reviewFlowCall(name, args, enabled, policy, access, root,
            if (reuse) current?.grants else null, ws.isDeviceProject, automaticMemory)
    }

    // Only for preparing a local preview. Ask still requires a full check before execution.
    fun permitted(name:String, args:JSONObject):Boolean =
        decision(name, args, automaticMemory=false, reuse=false).outcome != ReviewOutcome.Blocked

    // Re-read all switches and evaluate the actual arguments after tool preparation,
    // even when the model saw this tool in an earlier schema. A preview may contain
    // source text or secrets. Never include it in a job failure, notification or audit.
    @Suppress("UNUSED_PARAMETER")
    suspend fun check(name:String, args:JSONObject, details:String = "", automaticMemory:Boolean = false):String? =
        withContext(Dispatchers.Main.immediate) {
            ensureActive()
            val decision = decision(name, args, automaticMemory, reuse=true)
            // A pending request is not a cancellation. The foreground gate records
            // the actual choice once the user has opened the matching conversation.
            if (!needsApproval(decision.reason)) synchronized(ReviewEntry) {
                val updated = ReviewEntry.prepend(settings.getString(ReviewEntry.key, "").orEmpty(), name, decision.outcome)
                settings.edit().putString(ReviewEntry.key, updated).apply()
            }
            decision.reason
        }

    companion object {
        fun needsApproval(reason:String?) = reason?.startsWith(approvalPrefix) == true
    }
}
