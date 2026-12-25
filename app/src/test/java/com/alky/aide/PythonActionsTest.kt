package com.alky.aide

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class PythonActionsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val item = PythonAction("times", "Double a number", "def run(args): return 2 * args['n']", """{"n":2}""")

    @Test fun atomicProjectRegistry() {
        val data = PythonFiles(tmp.root, "default")
        data.replace(null, item)
        assertThrows(IllegalStateException::class.java) { data.replace(null, item) }
        val reopened = PythonFiles(tmp.root, "default")
        assertEquals(listOf(item), reopened.tools())
        assertEquals(data.usedBytes(), data.projectBytes())
        val other = PythonFiles(tmp.root, UUID.randomUUID().toString())
        assertTrue(other.tools().isEmpty())
        reopened.replace(item, item.copy(enabled = false))
        assertThrows(IllegalStateException::class.java) { data.replace(item, null) }
        assertFalse(data.tools().single().enabled)
        other.replace(null, item)
        data.clear(false)
        assertTrue(data.tools().isEmpty())
        assertEquals(item, other.tools().single())
        other.clear(true)
        assertEquals(0L, other.usedBytes())
    }

    @Test fun validationAndApproval() {
        val all = toolGroups.getValue(pythonGroup)
        assertTrue(all.containsAll(pythonActions))
        assertTrue(permittedTools(all, AgentMode.PLAN, null).isEmpty())
        assertEquals(all.size, agentToolDefinitions(all).length())
        val args = JSONObject().put("code", item.program(item.sample))
        for (name in listOf(callPythonTool, registerPythonTool)) {
            assertEquals(ReviewEffect.Ask, ToolReviewPolicy().evaluate(name, args).effect)
            assertFalse(ToolReviewPolicy().evaluate(name, args).canRemember)
            val blocked = ToolReviewPolicy(tools = mapOf(pythonTool to ToolRule.Block))
            assertEquals(ReviewEffect.Block, blocked.evaluate(name, args, access = ExecutionAccess.Full).effect)
            val filtered = ToolReviewPolicy(blockedCommands = listOf("return 2"))
            assertEquals(ReviewEffect.Block, filtered.evaluate(name, args, access = ExecutionAccess.Full).effect)
        }
        assertThrows(IllegalArgumentException::class.java) { item.copy(name = "../bad") }
        assertThrows(IllegalArgumentException::class.java) { item.program("no") }
        assertThrows(IllegalArgumentException::class.java) { item.copy(source = "a".repeat(25000)) }
    }
}
