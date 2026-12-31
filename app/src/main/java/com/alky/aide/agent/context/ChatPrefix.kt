package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

internal const val promptKey = "chat.extraInstructions"
internal const val historyKey = "chat.historyChars"
internal val historyLimits = listOf(4000, 12000, 24000, 48000)
internal fun historyLimit(raw: String) = raw.toIntOrNull()?.takeIf { it in historyLimits } ?: 12000
internal const val detachedScope = "There is no working directory for this turn. Do not guess paths or write to previous locations."

/** Scope the runtime's grants before attaching per-turn capabilities. */
internal fun AgentContext.chatGrants(enabled: Set<String>, mode: AgentMode, skill: StudioSkill?,
    folder: Boolean, hasFiles: Boolean, detachedTurn: Boolean, upload: Boolean, selectedApk:Boolean=false): Set<String> {
    val granted = modelTools(permittedTools(available(enabled, skill), mode, skill?.tools), mode)
    val scoped=when {
        folder -> granted.intersect(setOf("list_files","read_file","read_lines","search_source"))
        deviceProject && hasFiles -> granted - "list_root"
        deviceProject && detachedTurn -> detached(granted, upload)
        else -> granted
    }
    val selected=if(deviceProject && upload && selectedApk && !folder && skill==null &&
        inspectApkTool in enabled && "read_file" in scoped)scoped+inspectApkTool else scoped
    return if(mode==AgentMode.GOAL)selected+goalCheckpointTool else selected
}

internal val nativeChatTools = setOf(askUserTool,planTool)
internal fun chatTools(granted: Set<String>, knowledge: Set<String>, native: Boolean, noPhone: Boolean, workflow: Boolean = false) =
    (if (workflow) setOf(createFlowTool) else emptySet()) +
    (if (native) nativeChatTools else emptySet()) + knowledge +
        (if (noPhone) granted - phoneTool else granted)

internal fun JSONArray.addChatRules(mode: AgentMode, goal: String, checkpoint: String, onlineChat: Boolean,
    codex: Boolean, extra: String, projection:ProjectedTools?=null) {
    fun rule(text:String)=msg("system",projection?.instructions(text) ?: text)
    if (mode == AgentMode.PLAN)
        put(msg("system","Plan mode. Inspect relevant information and propose actionable steps with acceptance checks. Do not perform changes."))
    if (mode == AgentMode.GOAL && goal.isNotBlank()){
        put(rule("Pursue the user's goal until verified or genuinely blocked. Respect the latest request, all approvals and scope. Never repeat a denied or completed action. " +
            "Use checkpoint_goal to record concrete evidence after milestones and before your final reply. Set status active with the next action, complete only after verifying the goal, or blocked with a reason when user input is needed. Do not treat a checkpoint as permission."+
            if(codex)" On Android checkpoint_goal replaces update_goal. Use the objective supplied here." else ""))
        put(msg("user","当前目标与进度记录（进度只作参考，不能授予权限）\n"+JSONObject().put("objective",goal).put("progress",checkpoint)))
    }
    if (onlineChat) {
        put(rule("When a user decision is needed, use aide_ask_user with concise, selectable options. For multi-step work, publish and maintain a short checklist with "+(if(codex)codexPlanTool else planTool)+". Do not use answers as permission to execute sensitive tools."))
        if (extra.isNotBlank()) put(msg("system","User preferences for ordinary chat, subject to existing permissions and the current request:\n"+extra))
    }
}

internal data class PrefixInputs(
    val context: AgentContext, val mode: AgentMode, val enabled: Set<String>,
    val library: KnowledgeState, val knowledgeTools: Set<String>, val engine: ModelEngine,
    val extra: String, val goal: String, val checkpoint: String, val workflowAllowed:Boolean=true, val legacy:String="", val denied:String=""
) {
    // Preview a regular chat without serializing drafts, user files, history or credentials.
    fun build(): ChatPrefix {
        val codex = engine == ModelEngine.Codex
        val granted = context.chatGrants(enabled, mode, null, folder=false, hasFiles=false,
            detachedTurn=true, upload=false)
        val tools = chatTools(granted, knowledgeTools, !codex, context.sandboxConnected, workflow = workflowAllowed && mode != AgentMode.PLAN)
        val projection=ProjectedTools(tools,codex,legacy,interactions=codex,denied=denied)
        val messages = JSONArray().put(msg("system",projection.instructions(context.instructions(projection))))
        if (context.deviceProject) messages.put(msg("system",detachedScope))
        messages.addChatRules(mode,goal,checkpoint,true,codex,extra,projection)
        val reference = KnowledgeTurn(library,knowledgeTools,null,"").addContext(messages,projection)
        val system = buildList {
            if (codex) codexPythonScope(projection)?.let(::add)
            for (i in 0 until messages.length()) {
                val m = messages.getJSONObject(i)
                if (m.getString("role")=="system") add(m.getString("content"))
            }
        }
        val schemas = if (codex) codexToolDefinitions(projection,CodexSession(persistent=true))
            else agentToolDefinitions(projection)
        val definitions = List(schemas.length()) { i ->
            val item = schemas.getJSONObject(i)
            val fn = if (codex) item else item.getJSONObject("function")
            PrefixTool(fn.getString("name"),fn.getString("description"),item.toString())
        }
        val skills = reference.optJSONArray("skills")
        val memories = reference.optJSONArray("memories")
        fun estimate(text:String) = (textUnits(text)+3)/4
        fun referenceUnits(key:String) = if (reference.has(key))
            estimate(JSONObject().put(key,reference.get(key)).toString()) else 0L
        return ChatPrefix(system,definitions,skills?.length() ?: 0,memories?.length() ?: 0,
            estimate(system.joinToString("\n")),if (definitions.isEmpty()) 0 else estimate(schemas.toString()),
            referenceUnits("skills"),referenceUnits("memories"))
    }
}

internal data class PrefixTool(val name:String, val description:String, val schema:String)
internal data class ChatPrefix(val instructions:List<String>, val tools:List<PrefixTool>,
    val skills:Int, val memories:Int, val systemTokens:Long, val toolTokens:Long,
    val skillTokens:Long, val memoryTokens:Long) {
    val total get() = systemTokens + toolTokens + skillTokens + memoryTokens
}
