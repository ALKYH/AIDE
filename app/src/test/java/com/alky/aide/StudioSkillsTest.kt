package com.alky.aide

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioSkillsTest {
    @Test fun offlineSkillsRequestTheirDeclaredOperations() {
        val expected=mapOf(
            "/preview" to listOf("preview_file"),
            "/build" to listOf("build_apk"),
            "/overview" to listOf("list_files"),
            "/hello" to listOf("list_files","read_file","write_file","read_file"),
            "/sandbox-inspect" to listOf("sandbox_inspect"),
            "/sandbox-frame" to listOf("sandbox_frame"),
            "/test" to listOf("run_project_tests"),
            "/test-results" to listOf("read_test_results"),
            "/kotlin-run" to listOf("create_run_kotlin"),
            "/release-check" to listOf("inspect_release"),
            "/counter" to listOf("list_files","write_file","build_apk"),
            "/todo" to listOf("list_files","read_file","write_file","build_apk")
        )
        for(skill in studioSkills) {
            val history=JSONArray().put(msg("user",skill.prompt))
            val actions=mutableListOf<String>()
            for(i in 0 until 8) {
                val answer=localStep(history) {error("Unexpected Kotlin template request")}
                val call=answer.optJSONArray("tool_calls")?.getJSONObject(0) ?: break
                history.put(answer)
                val function=call.getJSONObject("function").getString("name")
                assertTrue(function in skill.tools)
                actions+=function
                val output=when(function) {
                    "list_files" -> "index.html\nstyle.css\ntasks.md"
                    "read_file" -> if(skill.command=="/hello")helloTasks else "<h1>My app</h1>"
                    else -> "完成"
                }
                history.put(msg("tool",output).put("tool_call_id",call.getString("id")))
            }
            assertEquals(expected.getValue(skill.command),actions)
        }
    }
}
