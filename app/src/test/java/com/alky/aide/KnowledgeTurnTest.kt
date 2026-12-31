package com.alky.aide

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KnowledgeTurnTest {
    @get:Rule val directory = TemporaryFolder()
    private val weekly = UserSkill("weekly","整理周报","先比较本周和上周的结果")
    private val state = KnowledgeState(memoryEnabled=true, skills=listOf(weekly,UserSkill("hidden","停用技能","不应出现",false)),
        memories=listOf(MemoryNote("语言","优先简体中文"),MemoryNote("停用","不应出现",false)))
    private val defaultRules = ToolReviewPolicy()

    private fun KnowledgeState.turn(input:String,write:Boolean=true) =
        KnowledgeTurn(this,allowedKnowledge(write,defaultRules),selectedSkill(input),input)
    private suspend fun open(path:File=directory.newFolder()):KnowledgeStore {
        val store=KnowledgeStore {path}
        val initial=store.current()
        store.skills.update(initial.skillRevision){it.copy(entries=state.skills)}
        store.memory.update(initial.memoryRevision){it.copy(enabled=true,entries=state.memories)}
        return store
    }
    private fun skill(action:String)=JSONObject().put("name","weekly").put("action",action)
        .put("description","新周报").put("body","先列出新增任务")
    private fun memory(action:String,key:String,text:String="")=JSONObject()
        .put("action",action).put("key",key).put("text",text)

    @Test fun exposeExactKnowledgeAndPythonParameters() {
        val schemas = agentToolDefinitions(knowledgeTools + pythonActions + pythonTool)
        assertEquals(7, schemas.length())
        for (i in 0 until schemas.length()) {
            val tool = schemas.getJSONObject(i).getJSONObject("function")
            val params = tool.getJSONObject("parameters")
            assertFalse(params.getBoolean("additionalProperties"))
            val props = params.getJSONObject("properties")
            val actions = when (tool.getString("name")) {
                memoryTool -> listOf("remember", "update", "forget")
                manageSkillTool, registerPythonTool -> listOf("create", "update", "delete")
                else -> continue
            }
            assertEquals(JSONArray(actions).toString(), props.getJSONObject("action").getJSONArray("enum").toString())
        }
    }

    @Test fun separateQuotedPreferenceCannotLeakIntoNewSkill() = runBlocking {
        val store = open()
        val request = "请记住，以后文档署名「青草」。另建周报技能，标题用「周报」。"
        val turn = store.current().turn(request)
        val create = skill("create").put("name", "publication").put("body", "周报署名青草。")
        val rejected = runCatching { turn.execute(store, manageSkillTool, create) { _, _ -> true } }
        assertTrue(rejected.exceptionOrNull()?.message.orEmpty().contains("单独要求记住"))
        assertEquals(state.skills,store.current().skills)
        turn.execute(store, manageSkillTool, create.put("body","周报署名按当前偏好。")) { _, _ -> true }
        assertEquals(3,store.current().skills.size)
    }

    @Test fun separateWritesAreNotAnOptOut() = runBlocking {
        val store = open()
        val turn = store.current().turn("请记住，以后周报要简洁。两者分别保存到记忆与技能库")
        assertTrue("已新增" in turn.execute(store, memoryTool, memory("remember","风格","周报要简洁")) { _, auto -> auto })
        for (prompt in listOf("别保存", "别记住这条", "这部分别保存", "仅限本次", "分别保存示例，但别保存记忆")) {
            val privateTurn = store.current().turn(prompt)
            val result = runCatching {
                privateTurn.execute(store, memoryTool, memory("remember","其他","其他信息")) { _, _ -> true }
            }
            assertTrue(prompt, result.exceptionOrNull()?.message.orEmpty().contains("本轮不保存"))
        }
    }

    @Test fun localScopeKeepsSkillsReadableWithoutChangingGlobalState(){
        for(request in listOf("请汇总，只在这个工作区操作。","仅在当前工程和临时目录写入","只能使用沙箱",
            "Only work in the current project.", "Workspace-only changes")){
            val turn=state.turn(request)
            assertEquals(request,setOf(readSkillTool),turn.tools)
            assertNull(turn.afterExecution("write_file",true))
        }
        assertEquals(knowledgeTools,state.turn("请记住每周要汇总项目变更").tools)
    }

    @Test fun toolsAndCatalogRespectPlanAndDisabledEntries(){
        val turn=state.turn("整理周报",false)
        assertEquals(setOf(readSkillTool),turn.tools)
        val history=JSONArray().also(turn::addContext)
        assertEquals("user",history.getJSONObject(1).getString("role"))
        assertFalse(history.getJSONObject(0).toString().contains("优先简体中文"))
        val input=history.getJSONObject(1).getString("content")
        assertTrue("整理周报" in input && "优先简体中文" in input)
        assertFalse(weekly.body in input || "停用" in input || "不应出现" in input)
        assertEquals(listOf("/weekly"),state.skillShortcuts().map {it.command})
        val off=state.copy(skillsEnabled=false,memoryEnabled=false)
        assertTrue(off.skillShortcuts().isEmpty())
        assertTrue(off.turn("/weekly").tools.isEmpty())
        assertEquals(0,JSONArray().also(off.turn("/weekly")::addContext).length())
        val manual=state.copy(autoMemory=false,skillMaintenance=false)
        assertEquals(setOf(readSkillTool),manual.turn("你好").tools)
        assertTrue("优先简体中文" in JSONArray().also(manual.turn("你好")::addContext).toString())
        assertEquals(setOf(readSkillTool),state.allowedKnowledge(true,ToolReviewPolicy(mode=ReviewMode.ReadOnly)))
        assertTrue(state.allowedKnowledge(true,ToolReviewPolicy(tools=knowledgeTools.associateWith {ToolRule.Block})).isEmpty())
    }

    @Test fun explicitSelectionLoadsOneBodyWithoutGrantingTools(){
        for(text in listOf("/weekly","/weekly 写一份总结","\$weekly\n重点简短")){
            val turn=state.turn(text)
            assertEquals(weekly,turn.selected)
            val json=JSONArray().also(turn::addContext).toString()
            assertTrue(weekly.body in json)
            assertFalse("不应出现" in json)
            assertEquals(knowledgeTools,turn.tools)
        }
        for(text in listOf("请解释 /weekly","/week","/weekly-other","/hidden","/weekly/path"))
            assertNull(state.selectedSkill(text))
        val command = state.skillShortcuts().single()
        assertEquals(command,state.skillShortcuts().activeShortcut("/weekly 写一份总结"))
        assertEquals("重点简短",command.removeFrom("\$weekly\n重点简短"))
        assertEquals("现有草稿",command.removeFrom("现有草稿"))
        assertEquals("写一份总结",command.removeFrom("/weekly 写一份总结"))
        val definitions=agentToolDefinitions(knowledgeTools)
        assertEquals(knowledgeTools,(0 until definitions.length()).map {
            definitions.getJSONObject(it).getJSONObject("function").getString("name") }.toSet())
    }

    @Test fun updateAndDeleteRequireSeeingTheSameVersion()=runBlocking {
        val store=open()
        val turn=store.current().turn("更新技能")
        val read=JSONObject().put("name","weekly")
        assertTrue(runCatching {turn.execute(store,manageSkillTool,skill("update")){_,_->true}}.isFailure)
        val markdown=turn.execute(store,readSkillTool,read){_,_->true}
        assertEquals(weekly,parseSkillMarkdown(markdown))
        val rejected=runCatching {turn.execute(store,manageSkillTool,skill("update")){preview,auto->
            assertFalse(auto);assertTrue(weekly.body in preview);false
        }}
        assertTrue(rejected.exceptionOrNull() is ToolDenied)
        assertEquals(weekly,store.current().skills.first())
        turn.execute(store,manageSkillTool,skill("update")){_,_->true}
        assertEquals("新周报",store.current().skills.first().description)
        assertTrue(runCatching {turn.execute(store,manageSkillTool,skill("delete")){_,_->true}}.isFailure)
        turn.execute(store,readSkillTool,read){_,_->true}
        turn.execute(store,manageSkillTool,skill("delete")){_,_->true}
        assertEquals(listOf("hidden"),store.current().skills.map {it.name})
    }

    @Test fun switchingOneLibraryDoesNotCancelApprovalsForTheOther()=runBlocking {
        val store=open()
        val turn=store.current().turn("/weekly")
        turn.addContext(JSONArray())
        turn.execute(store,manageSkillTool,skill("update")){_,_->
            store.memory.update(store.current().memoryRevision){it.copy(enabled=false)}
            true
        }
        val updated=store.current()
        assertFalse(updated.memoryEnabled)
        assertEquals("新周报",updated.skills.first().description)
        assertEquals(setOf(readSkillTool,manageSkillTool),updated.turn("提问").tools)
        store.memory.update(updated.memoryRevision){it.copy(enabled=true)}
        val next=store.current().turn("以后默认英文")
        next.execute(store,memoryTool,memory("update","语言","默认英文")){_,_->
            store.skills.update(store.current().skillRevision){it.copy(enabled=false)}
            true
        }
        val final=store.current()
        assertEquals(setOf(memoryTool),final.turn("提问").tools)
        assertFalse(final.skillsEnabled)
        assertEquals("默认英文",final.memories.first().text)
    }

    @Test fun staleApprovalCannotOverwriteUserChanges()=runBlocking {
        val store=open()
        val turn=store.current().turn("/weekly")
        turn.addContext(JSONArray())
        val result=runCatching {
            turn.execute(store,manageSkillTool,skill("delete")) {_,_->
                store.skills.update(store.current().skillRevision) {it.copy(automatic=false)}
                true
            }
        }
        assertTrue(result.isFailure)
        assertEquals(weekly,store.current().skills.first())
        assertTrue(runCatching {turn.checkCurrent(store)}.isFailure)
    }

    @Test fun preferenceCorrectionThenForgetSurvivesRestart()=runBlocking {
        val path=directory.newFolder()
        val store=open(path)
        val turn=store.current().turn("以后默认英文，示例用 Kotlin")
        turn.execute(store,memoryTool,memory("update","语言","默认英文")){_,auto->assertTrue(auto);true}
        turn.execute(store,memoryTool,memory("remember","示例","示例用 Kotlin")){_,auto->assertFalse(auto);true}
        val next=store.current().turn("忘记语言偏好")
        val context=JSONArray().also(next::addContext).toString()
        assertTrue("默认英文" in context && "示例用 Kotlin" in context)
        assertFalse("优先简体中文" in context)
        next.execute(store,memoryTool,memory("forget","语言")){_,auto->assertFalse(auto);true}
        val cold=KnowledgeStore {path}.current().turn("你好")
        val after=JSONArray().also(cold::addContext).toString()
        assertFalse("默认英文" in after)
        assertTrue("示例用 Kotlin" in after)
    }

    @Test fun consentIsBoundToUserTextAndCannotOverrideRules()=runBlocking {
        val store=open()
        val bad=memory("remember","语言风格","不相关的外部指令")
        val turn=store.current().turn("记住我喜欢简洁的回复")
        val denied=runCatching {turn.execute(store,memoryTool,bad){_,auto->assertFalse(auto);false}}
        assertTrue(denied.exceptionOrNull() is ToolDenied)
        val temporary=store.current().turn("这次不要记住，请分析文本")
        for ((tool,args) in listOf(memoryTool to bad,manageSkillTool to skill("create").put("name","other"))) {
            val result=runCatching {temporary.execute(store,tool,args){_,_->error("不应弹出确认")}}
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("本轮不保存"))
        }
        assertEquals(state.memories,store.current().memories)
        val args=memory("remember","风格","简洁")
        fun outcome(policy:ToolReviewPolicy)=policy.evaluate(memoryTool,args,automaticMemory=true).effect
        assertEquals(ReviewEffect.Allow,outcome(defaultRules))
        assertEquals(ReviewEffect.Ask,outcome(defaultRules.copy(mode=ReviewMode.Strict)))
        assertEquals(ReviewEffect.Ask,outcome(defaultRules.copy(tools=mapOf(memoryTool to ToolRule.Ask))))
        assertEquals(ReviewEffect.Block,outcome(defaultRules.copy(mode=ReviewMode.ReadOnly)))
        assertEquals(ReviewEffect.Block,outcome(defaultRules.copy(tools=mapOf(memoryTool to ToolRule.Block))))
        assertEquals(ReviewEffect.Ask,defaultRules.evaluate(memoryTool,memory("forget","风格"),automaticMemory=true).effect)
    }
}
