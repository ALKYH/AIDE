package com.alky.aide

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FlowPermissionTest {
    private val groups = toolGroups.keys.joinToString(",")
    private val enabled = configuredAgentTools(groups, "", "on", "on", true) + planTool + "ask_user" + knowledgeTools
    private val defaults = ToolReviewPolicy()
    private fun path(value:String) = JSONObject().put("path", value)
    private fun command(value:String) = JSONObject().put("command", value)
    private fun review(name:String, args:JSONObject = JSONObject(), access:ExecutionAccess = ExecutionAccess.Restricted,
        policy:ToolReviewPolicy = defaults) = reviewFlowCall(name, args, enabled, policy, access)

    @Test fun groupsSwitchesAliasesAndAssociatedToolsCannotBeBypassed() {
        val reads = configuredAgentTools("文件读取", "", "off", "off", false)
        assertEquals(toolGroups.getValue("文件读取"), reads)
        val blocked = configuredAgentTools(groups, "exec_command,read_file,write_file,list_files,$pythonTool", "on", "on", true)
        assertTrue(blocked.intersect(setOf("read_lines","search_source","git_diff")).isEmpty())
        assertTrue(blocked.intersect(pythonActions + setOf("terminal_command", termuxPackagesTool,
            "inspect_asset", "transform_media", "create_document", inspectApkTool, "list_root")).isEmpty())
        val denial = reviewFlowCall("shell", command("pwd"), blocked, defaults, ExecutionAccess.Full)
        assertEquals(ReviewOutcome.Blocked, denial.outcome)
        assertFalse(FlowPermission.needsApproval(denial.reason))
        assertEquals(ReviewOutcome.Blocked, review("unknown", access=ExecutionAccess.Full).outcome)
    }

    @Test fun coldStartAndStricterRulesNeverRestoreFullAccess() {
        assertEquals(ExecutionAccess.Restricted, flowAccess(defaults, false, null))
        assertEquals(ExecutionAccess.Auto, flowAccess(defaults, true, null))
        assertEquals(ExecutionAccess.Full, flowAccess(defaults, false, ExecutionAccess.Full))
        for (policy in listOf(defaults.copy(invalid=true), defaults.copy(mode=ReviewMode.Strict),
                defaults.copy(mode=ReviewMode.ReadOnly))) {
            assertEquals(ExecutionAccess.Restricted, flowAccess(policy, true, ExecutionAccess.Full))
        }
        assertEquals(ReviewOutcome.Blocked, review("list_root", path("/"), ExecutionAccess.Full).outcome)
        assertEquals(ReviewOutcome.Full, reviewFlowCall("list_root", path("/"), enabled, defaults,
            ExecutionAccess.Full, rootVerified=true).outcome)
    }

    @Test fun autoReviewsTheActualCommandAndRestrictedCanRead() {
        assertEquals(ReviewOutcome.Allowed, review("read_file", path("tasks.md")).outcome)
        assertEquals(ReviewOutcome.Allowed, review("shell", command("pwd")).outcome)
        assertEquals(ReviewOutcome.Allowed, review("search_source", JSONObject().put("query","class")).outcome)
        assertEquals(ReviewOutcome.Allowed, review("inspect_asset", path("manual.pdf")).outcome)
        assertTrue(FlowPermission.needsApproval(review("inspect_asset", path(".env")).reason))
        assertEquals(ReviewOutcome.Auto, review("shell", command("pwd"), ExecutionAccess.Auto).outcome)
        assertEquals(ReviewOutcome.Auto, review("create_document", path("summary.txt"), ExecutionAccess.Auto).outcome)
        for (decision in listOf(
            review("terminal_command", command("pwd && date"), ExecutionAccess.Auto),
            review("read_file", path(".env"), ExecutionAccess.Auto),
            review(pythonTool, JSONObject().put("code", "print(1)"), ExecutionAccess.Auto),
            review("list_files", policy=defaults.copy(mode=ReviewMode.Strict))
        )) {
            assertTrue(FlowPermission.needsApproval(decision.reason))
            assertEquals(ReviewOutcome.Cancelled, decision.outcome)
        }
    }

    @Test fun fullStillHonorsPolicyAndVerifiedPythonCode() {
        val policy = defaults.copy(blockedCommands=listOf("hidden_marker"),
            tools=mapOf("write_file" to ToolRule.Block))
        assertNull(review("shell", command("pwd && date"), ExecutionAccess.Full, policy).reason)
        for (decision in listOf(
            review("create_document", path("summary.txt"), ExecutionAccess.Full, policy),
            review(callPythonTool, JSONObject(), ExecutionAccess.Full, policy),
            review(callPythonTool, JSONObject().put("code", "print('hidden_marker')"), ExecutionAccess.Full, policy),
            review("read_file", path("../tasks.md"), ExecutionAccess.Full, policy)
        )) {
            assertEquals(ReviewOutcome.Blocked, decision.outcome)
            assertFalse(FlowPermission.needsApproval(decision.reason))
            assertFalse(decision.reason.orEmpty().contains("hidden_marker"))
        }
    }

    @Test fun conversationConsentIsScopedAndRevocable() {
        val grants = ConversationGrants()
        val auto = ExecutionAccess.Auto
        val scope = GrantScope("write_file", auto, "report.md")
        grants.remember(scope, defaults)
        fun edit(file:String, rules:ToolReviewPolicy = defaults) = reviewFlowCall(
            "write_file", path(file), enabled, rules, auto, grants=grants)
        assertEquals(ReviewOutcome.Conversation, edit("report.md").outcome)
        assertTrue(FlowPermission.needsApproval(edit("other.md").reason))
        assertTrue(FlowPermission.needsApproval(edit("report.md", defaults.copy(blockCredentials=true)).reason))
        assertEquals(ReviewOutcome.Blocked, edit("report.md", defaults.copy(blockedPaths=listOf("report"))).outcome)
        grants.revoke(scope)
        assertTrue(FlowPermission.needsApproval(edit("report.md").reason))
        grants.remember(scope, defaults)
        grants.close()
        assertTrue(FlowPermission.needsApproval(edit("report.md").reason))
    }

    @Test fun deviceWorkspacesCannotReuseProjectWideConsent() {
        val grants = ConversationGrants()
        val access = ExecutionAccess.Restricted
        val args = path("file.md")
        grants.remember(GrantScope("write_file", access), defaults)
        fun check(exact:Boolean) = reviewFlowCall("write_file", args, enabled, defaults, access,
            grants=grants, exactScope=exact)
        assertNull(check(false).reason)
        assertTrue(FlowPermission.needsApproval(check(true).reason))
        grants.remember(GrantScope("write_file", access, "file.md"), defaults)
        assertNull(check(true).reason)
        args.put("output", "different.md")
        assertTrue(FlowPermission.needsApproval(check(true).reason))
    }

    @Test fun bothPlanNamesAndKnowledgeUseTheSameRules() {
        for (id in listOf(planTool, codexPlanTool, askUserTool, "request_user_input", readSkillTool)) {
            assertNull(review(id).reason)
            val blocked = defaults.copy(tools=mapOf(reviewTool(id)!!.id to ToolRule.Block))
            assertEquals(ReviewOutcome.Blocked, review(id, access=ExecutionAccess.Full, policy=blocked).outcome)
        }
        val args = JSONObject().put("action", "remember")
        assertTrue(FlowPermission.needsApproval(review(memoryTool, args).reason))
        assertNull(reviewFlowCall(memoryTool, args, enabled, defaults, ExecutionAccess.Restricted, automaticMemory=true).reason)
        assertEquals(ReviewOutcome.Blocked, reviewFlowCall(memoryTool, args, enabled - memoryTool,
            defaults, ExecutionAccess.Full, automaticMemory=true).outcome)
    }
}
