package com.alky.aide

import com.alky.aide.engine.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FlowCheckpointTest {
    private fun prompt(body: String) = FlowNode(prompt = body)
    private val branch = FlowNode(kind = FlowKind.Condition, prompt = "decide",
        yes = listOf(prompt("yes {{round}} {{index}} {{last}}")),
        no = listOf(prompt("no {{round}} {{index}} {{last}}")))
    private val local = FlowNode(kind = FlowKind.Condition, rule = "contains", match = "7",
        yes = listOf(prompt("matched {{last}}")))
    private val program = FlowSpec("test", listOf(prompt("start"), FlowNode(kind = FlowKind.Loop,
        repeat = 4, yes = listOf(branch, local)), prompt("done {{round}} {{last}}")))

    @Test fun everyBoundaryReproducesTheExactSuffixWithoutReplayingActions() = runBlocking {
        val sent = mutableListOf<String>()
        val positions = mutableListOf(FlowPosition())
        suspend fun send(node: FlowNode, text: String): String {
            sent += text
            return if (node == branch) if (sent.size % 3 == 0) "NO" else "YES" else "receipt " + sent.size
        }
        val expected = runResumableFlow(program, ::send, save = { p, pending ->
            if (pending == null) positions += p else assertEquals(sent.size, p.sent)
        }) { _, _, _ -> }
        val original = sent.toList()
        assertTrue(positions.last().path.all { it in "PYNyn" })
        assertTrue(positions.last().path.contains("N"))
        assertTrue(positions.last().path.contains("y"))
        for (p in positions) {
            sent.clear()
            sent.addAll(original.take(p.sent))
            val result = runResumableFlow(program, ::send, position = p) { _, _, _ -> }
            assertEquals(original, sent)
            assertEquals(expected, result)
        }
    }

    @Test fun failedRequestDoesNotAdvanceTheCursor() = runBlocking {
        var checkpoint = FlowPosition()
        var pending: FlowNode? = null
        val failure = runCatching {
            runResumableFlow(program, { node, _ -> if (node == branch) "unsure" else "first" },
                save = { p, node -> checkpoint = p; pending = node }) { _, _, _ -> }
        }
        assertTrue(failure.isFailure)
        assertEquals(FlowPosition("P", "first"), checkpoint)
        assertEquals(branch, pending)
    }

    @Test fun invalidPathsNeverDispatch() = runBlocking {
        for (path in listOf("PQ", "Y", "PP", "Py", "P".repeat(1001), "PYN")) {
            var sent = false
            val result = runCatching {
                runResumableFlow(program, { _, _ -> sent = true; "YES" },
                    position = FlowPosition(path)) { _, _, _ -> }
            }
            assertTrue(path, result.isFailure)
            assertFalse(sent)
        }
    }

    @Test fun largeRunResumesAtTheLastIteration() = runBlocking {
        val plan = FlowSpec("long", listOf(FlowNode(kind = FlowKind.Loop, repeat = 50,
            yes = List(19) { prompt("{{index}} {{round}} {{last}}") })))
        val sent = mutableListOf<String>()
        runResumableFlow(plan, { _, text -> sent += text; "done" },
            position = FlowPosition("P".repeat(949), "result")) { _, _, _ -> }
        assertEquals(listOf("50 950 result"), sent)
    }
}
