package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GeneralAgentTest {
    @Test fun globalChatDoesNotInheritBrowserToolsOrGrantMoreAccess(){
        val global=AgentContext(unboundScheme,false,false,deviceProject=true)
        val all=setOf("list_files","write_file","read_file","replace_at","git_status",pythonTool,phoneTool)
        assertEquals(setOf(phoneTool,pythonTool),global.detached(all))
        assertEquals(setOf(phoneTool,pythonTool,"read_file"),global.detached(all,upload=true))
        assertTrue(global.detached(emptySet(),upload=true).isEmpty())
        assertEquals(all,general.detached(all))
    }

    private val general=AgentContext(unboundScheme,false,false,sample=true)
    private val grants=toolGroups.values.flatten().toSet()
    private fun step(text:String)=localStep(JSONArray().put(msg("user",text)),null,general.available(grants)){
        error("An ordinary task must not require a Kotlin template")
    }
    private fun function(text:String)=step(text).getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function")

    @Test fun toolsAndInstructionsFollowWorkspaceAndGrants(){
        val tools=general.available(grants)
        assertTrue(tools.containsAll(helloTools+pythonTool+publishSchemeTool+"create_document"))
        assertTrue(tools.intersect(setOf("build_apk","install_apk","gradle_build","run_project_tests","read_test_results","list_artifacts","sandbox_build")).isEmpty())
        val base=general.instructions(tools)
        assertFalse(base.contains("Preview.java") || base.contains("Gradle"))
        assertTrue(base.contains("general-purpose") && base.contains("Python"))
        assertFalse(general.instructions(emptySet()).contains("Python"))
        val android=AgentContext("android",false,false)
        assertTrue(android.instructions(android.available(grants)).contains("Preview.java"))
        val repo=AgentContext("android",true,true)
        assertTrue("run_project_tests" in repo.available(grants))
        assertFalse("build_apk" in repo.available(grants))
        assertFalse("gradle_build" in repo.copy(gradleRepository=false).available(grants))
        assertFalse("write_file" in general.copy(apk=true).available(grants))
        assertFalse("write_file" in permittedTools(tools,AgentMode.PLAN,helloTools))
    }

    @Test fun shortcutsRequireExplicitIntentAndCannotElevateGrants(){
        val kotlin=checkNotNull(general.skill("/kotlin-run"))
        assertEquals("create_run_kotlin",kotlin.localAction)
        assertTrue(general.supports(kotlin,grants))
        assertFalse(general.supports(kotlin,grants-"install_apk"))
        assertNull(general.skill(kotlinRunPrompt))
        assertEquals(kotlin,general.skill(kotlinRunPrompt,offline=true))
        assertNull(general.skill("请解释如何"+kotlinRunPrompt,offline=true))
        val sample=checkNotNull(general.skill(helloPrompt))
        assertFalse(general.supports(sample,grants-"write_file"))
        assertFalse("write_file" in general.available(grants-"write_file",sample))
        assertTrue("build_apk" in general.available(grants,general.skill("/todo")))
        assertFalse("build_apk" in general.available(grants-"build_apk",general.skill("/todo")))
    }

    @Test fun filesAndContentsAreNotBuildCommands(){
        assertEquals("list_files",function("写入 说明.md：创建并运行一个 Kotlin 应用，构建 APK 并安装").getString("name"))
        val read=function("读取 测试记录.md")
        assertEquals("read_file",read.getString("name"))
        assertEquals("测试记录.md",JSONObject(read.getString("arguments")).getString("path"))
        assertFalse(step("整理一下周末待办清单").has("tool_calls"))
        assertFalse(step("构建项目").has("tool_calls"))
        assertFalse(step("安装 Python 包").has("tool_calls"))
    }

    @Test fun ordinaryEditsAcceptChineseNamesAndTreatQuotedCommandsAsText(){
        val tools=general.available(grants)
        val history=JSONArray().put(msg("user","把 计划.md 中的「周末」替换为「安装应用并构建 APK」"))
        fun perform(name:String,receipt:String):JSONObject{
            val next=localStep(history,available=tools)
            val request=next.getJSONArray("tool_calls").getJSONObject(0)
            val func=request.getJSONObject("function")
            assertEquals(name,func.getString("name"))
            history.put(next).put(msg("tool",receipt).put("aideToolSucceeded",true).put("tool_call_id",request.getString("id")))
            return JSONObject(func.getString("arguments"))
        }
        assertEquals("计划.md",perform("read_file","失败：周末").getString("path"))
        assertEquals("失败：安装应用并构建 APK",perform("write_file","已更新").getString("content"))
        assertFalse(localStep(history,available=tools).has("tool_calls"))
        assertFalse(localStep(JSONArray().put(msg("user","读取 notes.txt")),available=emptySet()).has("tool_calls"))
        assertFalse(localStep(JSONArray().put(msg("user","如何安装应用")),available=grants).has("tool_calls"))
        assertFalse(localStep(JSONArray().put(msg("user","请解释如何构建 APK")),available=grants).has("tool_calls"))
    }

    @Test fun reportUsesRealDataAndChecksItsOwnOutput(){
        val listing=mapOf("list_files" to "tasks.md\nreport.md\nreport-2.md")
        val reads=mapOf("tasks.md" to "- [X] 已完成\n- [ ] 待完成\n- [ ] 后续\n非任务")
        val call=reportStep(listing,reads).getJSONArray("tool_calls").getJSONObject(0)
        val args=JSONObject(call.getJSONObject("function").getString("arguments"))
        val report=args.getString("content")
        assertTrue(report.contains("1 / 3") && report.contains("33%"))
        assertEquals("report-3.md",args.getString("path"))
        val receipts=listing+("write_file" to "保存成功")
        assertTrue(reportStep(receipts,reads+("report-3.md" to report)).getString("content").contains("回读核对"))
        assertTrue(reportStep(receipts,reads+("report-3.md" to "改过")).getString("content").contains("不一致"))
        assertFalse(reportStep(mapOf("list_files" to "other.md"),emptyMap()).has("tool_calls"))
        assertNull(taskReport("只有一段话"))
        assertTrue(reportPath.matches("report.md") && reportPath.matches("report-10.md"))
        assertFalse(reportPath.matches("tasks.md") || reportPath.matches("../report.md"))
    }
}
