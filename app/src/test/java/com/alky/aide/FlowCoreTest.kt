package com.alky.aide

import com.alky.aide.engine.FlowKind
import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec
import com.alky.aide.engine.runFlow

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FlowCoreTest {
    private val valid = """{"version":1,"name":"巡检","steps":[{"kind":"prompt","prompt":"概览"}]}"""
    private fun prompt(text: String) = FlowNode(prompt = text)
    private fun loop(vararg nodes: FlowNode) = FlowNode(kind = FlowKind.Loop, yes = nodes.toList())

    @Test fun watchedPathIsInsertedOnceAndMissingScopeCannotSend()=runBlocking {
        val plan=FlowSpec("监控",listOf(prompt("读取 {{file}}")))
        val result=runFlow(plan,{_,text->text},file="资料/{{round}}.csv"){_,_,_->}
        assertEquals("读取 资料/{{round}}.csv",result)
        assertTrue(runCatching {runFlow(plan,{_,_->fail("sent without file");""}){_,_,_->}}.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun parseAndRoundTripFencedPlan() {
        val sample = FlowDsl.generation("检查我的方案").lineSequence().first { it.trimStart().startsWith("{") }.trim()
        val spec = FlowDsl.parse("预览\r\n```json\r\n$sample\r\n```\r\n结束")
        assertEquals(spec, FlowDsl.parse(FlowDsl.encode(spec)))
        assertEquals(FlowKind.Loop, spec.steps[1].yes.single().kind)
        val escaped = FlowSpec("特殊字符", listOf(prompt("读 \"notes\"\r\n[]{}\\🌳")))
        assertEquals(escaped, FlowDsl.parse(FlowDsl.encode(escaped)))
        assertThrows(IllegalArgumentException::class.java) {
            FlowDsl.parse("```json\n$valid\n```\n```json\n$valid\n```")
        }
    }

    @Test fun draftsCanBeSavedButCannotBeRunOrImported() {
        val empty = FlowSpec("草稿", emptyList())
        for (spec in listOf(empty, empty.copy(steps = listOf(prompt(""))),
            empty.copy(steps = listOf(loop())), empty.copy(steps = listOf(FlowNode(kind = FlowKind.Condition))))) {
            val encoded = FlowDsl.encode(spec)
            assertEquals(spec, FlowDsl.draft(encoded))
            assertThrows(IllegalArgumentException::class.java) { FlowDsl.parse(encoded) }
            assertThrows(IllegalArgumentException::class.java) { FlowDsl.validate(spec) }
        }
    }

    @Test fun refusesDangerousOrMalformedInput() {
        listOf(
            valid + "{}",
            valid.replace(":1", ":2"),
            valid.replace(":1", ":\"1\""),
            valid.replace(":1", ":1.0"),
            valid.replace(":1", ":01"),
            valid.replace(":1", ":1,\"version\":1"),
            valid.replace("\"version\"", "version"),
            valid.replace("\"name\"", "/*comment*/\"name\""),
            valid.replace("\"kind\"", "\"kind\": \"prompt\", \"\\u006bind\""),
            valid.replace("\"kind\"", "\"schedule\": \"always\", \"kind\""),
            valid.replace("\"kind\"", "\"repeat\": 2, \"kind\""),
            valid.replace(":\"prompt\"", ":\"run_shell\""),
            valid.replace("概览", "a".repeat(8193)),
            valid.replace("概览", "a\nb"),
            valid.replace("概览", "\\u0000"),
            valid.replace("概览", "\\u123x"),
            valid.replace("概览", "\\q"),
            valid.replace("\"概览\"", "null"),
            valid.replace("\"概览\"", "42"),
            valid.replace("\"概览\"", "\"概览\","),
            valid.replace("\"概览\"", "\"概览\", \"id\":\"../x\""),
            valid.replace("\"name\"", "\"name" + " ".repeat(524288) + "\""),
            valid.replace("[", """[{"kind":"loop","repeat":1,"yes":""".repeat(300))
        ).forEach { raw ->
            assertThrows(raw.take(160), IllegalArgumentException::class.java) { FlowDsl.parse(raw) }
        }
    }

    @Test fun boundsBothShapeAndWorstPossiblePath() {
        val item = prompt("单步")
        fun invalid(vararg nodes: FlowNode) {
            assertThrows(IllegalArgumentException::class.java) { FlowDsl.validate(FlowSpec("校验", nodes.toList())) }
        }
        invalid(item, item)
        invalid(loop(item).copy(repeat = 0))
        invalid(loop(item).copy(repeat = 51))
        invalid(loop(loop(loop(loop(loop(loop(item)))))))
        invalid(loop(loop(item).copy(repeat = 50)).copy(repeat = 50))
        invalid(*Array(201) { prompt("测试") })
        val condition = FlowNode(kind = FlowKind.Condition, prompt = "是否继续？", yes = listOf(item))
        invalid(condition.copy(no = listOf(item)))
        invalid(condition.copy(rule = "guess"))
        invalid(condition.copy(rule = "contains", match = ""))
        // Only one of the two branches can run.
        fun branch() = loop(loop(prompt("分支")).copy(repeat = 15)).copy(repeat = 40)
        FlowDsl.validate(FlowSpec("分支", listOf(condition.copy(yes = listOf(branch()), no = listOf(branch())))))
    }

    @Test fun modelRoutingKeepsTheLastAnswerAndExpandsVariablesOnce() = runBlocking {
        for ((answer, chosen) in listOf(" YES " to "真", "是" to "真", "no" to "假", "否" to "假")) {
            val route = FlowNode(kind = FlowKind.Condition, prompt = "判断 {{round}} {{last}}",
                yes = listOf(prompt("真 {{round}} {{last}}")), no = listOf(prompt("假 {{round}} {{last}}")))
            val sent = mutableListOf<String>()
            val result = runFlow(FlowSpec("判断", listOf(prompt("第一轮"), route)), { node, text ->
                sent += text
                if (node == route) answer else if (text == "第一轮") "原文 {{index}}" else "完成"
            }) { _, _, _ -> }
            assertEquals("完成", result)
            assertEquals(3, sent.size)
            assertTrue(sent[1].contains("YES") && sent[1].endsWith("判断 2 原文 {{index}}"))
            assertEquals("$chosen 3 原文 {{index}}", sent.last())
        }
    }

    @Test fun nestedLoopsRestoreTheOuterIndexAndLocalRoutesDoNotSend() = runBlocking {
        val branch = FlowNode(kind = FlowKind.Condition, rule = "notContains", match = "跳过",
            yes = listOf(prompt("尾 {{index}}")), no = listOf(prompt("不应出现")))
        val flow = FlowSpec("循环", listOf(loop(prompt("开 {{index}}"), loop(prompt("内 {{index}}/{{round}}")), branch),
            branch.copy(id = "last", rule = "contains", match = "执行", yes = listOf(prompt("结束 {{index}}")), no = emptyList())))
        val sent = mutableListOf<String>()
        val events = mutableListOf<String>()
        runFlow(flow, { _, text -> sent += text; "已执行" }) { _, status, info -> events += "$status $info" }
        assertEquals(listOf("开 1", "内 1/2", "内 2/3", "尾 1", "开 2", "内 1/6", "内 2/7", "尾 2", "结束 1"), sent)
        assertTrue(events.any { "循环 2/2 · 循环 1/2" in it })
        assertEquals(9, events.count { it.startsWith("success") && it.endsWith("已回复") })
    }

    @Test fun ambiguousRouteStopsBeforeEitherBranchOrLaterSteps() {
        val route = FlowNode(kind = FlowKind.Condition, prompt = "结果有效吗？",
            yes = listOf(prompt("通过")), no = listOf(prompt("未通过")))
        val calls = mutableListOf<FlowNode>()
        val events = mutableListOf<String>()
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                runFlow(FlowSpec("判断", listOf(route, prompt("结束"))), { node, _ ->
                    calls += node
                    "YES or NO"
                }) { _, status, _ -> events += status }
            }
        }
        assertEquals(listOf(route), calls)
        assertEquals(listOf("running", "failed"), events)
    }

    @Test fun stopsOnSendFailureOrOversizedExpansion() {
        for (exception in listOf(true, false)) {
            var calls = 0
            val events = mutableListOf<String>()
            assertThrows(Exception::class.java) {
                runBlocking {
                    runFlow(FlowSpec("测试", listOf(prompt("开始"), prompt("{{last}}{{last}}"), prompt("结束"))), { _, _ ->
                        calls++
                        if (exception) error("连接中断")
                        "x".repeat(40000)
                    }) { _, status, _ -> events += status }
                }
            }
            assertEquals(1, calls)
            assertEquals("failed", events.last())
        }
    }

    @Test fun cancellationNeverRunsAnotherStepOrMarksFailure() = runBlocking {
        val events = mutableListOf<String>()
        var calls = 0
        val job = launch {
            runFlow(FlowSpec("取消", listOf(loop(prompt("继续")))), { _, _ ->
                calls++
                cancel(CancellationException("用户停止"))
                "已回复"
            }) { _, status, _ -> events += status }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, calls)
        assertEquals(listOf("running", "running"), events)
    }
}
