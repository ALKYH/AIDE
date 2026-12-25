package com.alky.aide

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KnowledgeStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val example = UserSkill("note-2", "整理 #1 的内容，保留 \"原文\" 和换行\n✅", "# 步骤\n\n1. 确认目标\n2. 汇总")

    @Test fun exportsRoundTripWithoutChangingMarkdownOrTreatingItAsYaml() {
        assertEquals(example, parseSkillMarkdown(example.toSkillMarkdown()))
        val raw = """
            ---
            name: 'note-2' # 小写
            description: >-
              Review changes
              and write a summary.
            metadata:
              name: ignored
            allowed-tools: all
            ---
            ---
            # 保留正文
                code
        """.trimIndent()
        assertEquals(
            UserSkill("note-2", "Review changes and write a summary.", "---\n# 保留正文\n    code"),
            parseSkillMarkdown("\uFEFF" + raw.replace("\n", "\r\n"))
        )
        val single = "---\nname: demo\ndescription: 'don''t remove # within quotes'\n---\n步骤"
        assertEquals("don't remove # within quotes", parseSkillMarkdown(single).description)
    }

    @Test fun rejectsMalformedFilesAndReservedCommands() {
        for (name in listOf("review", "test", "device", "hello", "scheme", "a--b", "a/b", "Test", "-a", "a-", "x".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) {
                parseSkillMarkdown("---\nname: $name\ndescription: do\n---\ntext")
            }
        }
        for (raw in listOf(
            "# no header", "---\nname: ok\n---\nbody", "---\nname: ok\ndescription: x\n---",
            "---\nname: ok\nname: dup\ndescription: x\n---\nbody",
            "---\nname: ok\ndescription: \"open\n---\nbody",
            "---\nname: ok\ndescription: text\n---\n" + "x".repeat(24001)
        )) assertThrows(IllegalArgumentException::class.java) { parseSkillMarkdown(raw) }
    }

    @Test fun enforcesBudgetsAndRejectsSecretsWithoutEchoingContent() {
        val note = MemoryNote("Topic", "A")
        for (state in listOf(
            KnowledgeState(skills = listOf(example, example)),
            KnowledgeState(memories = listOf(note, note.copy(key = "topic"))),
            KnowledgeState(memories = listOf(note.copy(key = "x\ny"))),
            KnowledgeState(memories = listOf(note.copy(text = "x".repeat(601)))),
            KnowledgeState(memories = List(14) { MemoryNote("key-$it", "x".repeat(600)) }),
            KnowledgeState(memories = List(65) { MemoryNote("key-$it", "x") }),
            KnowledgeState(skills = List(33) { example.copy(name = "s-$it") }),
            KnowledgeState(memories = listOf(MemoryNote("密码", "should-not-echo"))),
            KnowledgeState(memories = listOf(note.copy(text = "https://test:should-not-echo@example.invalid/"))),
            KnowledgeState(skills = listOf(example.copy(body = "Bearer should-not-echo"))),
            KnowledgeState(skills = listOf(example.copy(body = """{"api_key":"should-not-echo"}""")))
        )) {
            val failure = assertThrows(IllegalArgumentException::class.java) { validateSkills(state.skills);validateMemories(state.memories) }
            assertFalse(failure.message.orEmpty().contains("should-not-echo"))
        }
    }

    @Test fun independentWritesAndRestores() = runBlocking {
        val dir = temp.newFolder()
        val store = KnowledgeStore { dir }
        assertEquals(KnowledgeState(),store.current())
        val skillChange = async { store.skills.update(0) {
            it.copy(enabled=false,automatic=false,entries=listOf(example.copy(enabled=false))) } }
        val noteChange = async { store.memory.update(0) {
            it.copy(enabled=true,automatic=false,entries=listOf(MemoryNote("语言","中文",false))) } }
        val saved = knowledgeSnapshot(skillChange.await(),noteChange.await())
        assertEquals(saved,KnowledgeStore { dir }.current())
        assertEquals(2,dir.listFiles()!!.size)
        val skillsFile = File(dir,"agent-skills.json")
        val memoryFile = File(dir,"agent-memory.json")
        assertFalse("中文" in skillsFile.readText())
        assertFalse(example.name in memoryFile.readText())
        val old = skillsFile.readBytes()
        store.memory.update(saved.memoryRevision) { it.copy(entries=emptyList()) }
        assertArrayEquals(old,skillsFile.readBytes())
        assertEquals(saved.skills,KnowledgeStore { dir }.current().skills)
        store.skills.update(saved.skillRevision) { it.copy(entries=emptyList()) }
        assertEquals(store.current(),KnowledgeStore { dir }.current())
    }

    @Test fun sameLibraryRejectsStaleApprovals() = runBlocking {
        val dir = temp.newFolder()
        val store = KnowledgeStore { dir }
        val revision = store.current().memoryRevision
        val results = (1..2).map { index ->
            async {
                runCatching { store.memory.update(revision) { it.copy(entries=listOf(MemoryNote("语言","版本 $index"))) } }
            }
        }.awaitAll()
        assertEquals(1,results.count { it.isSuccess })
        assertEquals(1,results.count { it.exceptionOrNull() is IllegalStateException })
        assertTrue(runCatching {
            store.skills.update(0) { it.copy(entries=listOf(example,example)) }
        }.isFailure)
        assertEquals(store.current(),KnowledgeStore { dir }.current())
    }

    private val legacy = """{"version":1,"revision":12,"skillsEnabled":true,"skillMaintenance":false,
        "memoryEnabled":true,"autoMemory":false,
        "skills":[{"name":"weekly","description":"整理","body":"摘要","enabled":false}],
        "memories":[{"key":"语言","text":"中文","enabled":true}]}"""

    @Test fun upgradesOnceAndNeverOverwritesACompletedHalf() = runBlocking {
        val dir=temp.newFolder()
        val old=File(dir,"agent-knowledge.json").apply {writeText(legacy)}
        val store=KnowledgeStore {dir}
        val loaded=store.current()
        assertFalse(old.exists())
        assertEquals(12L,loaded.skillRevision)
        assertFalse(loaded.autoMemory)
        assertFalse(loaded.skillMaintenance)
        assertEquals(UserSkill("weekly","整理","摘要",false),loaded.skills.single())
        assertEquals(MemoryNote("语言","中文"),loaded.memories.single())
        store.memory.update(12) { it.copy(entries=emptyList()) }
        old.writeText(legacy)
        assertTrue(File(dir,"agent-skills.json").delete())
        val restarted=KnowledgeStore {dir}.current()
        assertEquals(loaded.skills,restarted.skills)
        assertTrue(restarted.memories.isEmpty())
        assertFalse(old.exists())
    }

    @Test fun damagedFilesDoNotDisableOrOverwriteTheOtherFeature() = runBlocking {
        for (broken in listOf("agent-skills.json","agent-memory.json")) {
            val dir=temp.newFolder()
            val file=File(dir,broken).apply {writeText("bad")}
            val store=KnowledgeStore {dir}
            val state=store.current()
            if (broken=="agent-skills.json") {
                assertFalse(state.skillsEnabled)
                assertTrue(runCatching {store.skills.update(-2){it}}.isFailure)
                store.memory.update(0){it.copy(enabled=true)}
                assertTrue(KnowledgeStore {dir}.current().memoryEnabled)
            } else {
                assertFalse(state.memoryEnabled)
                assertTrue(runCatching {store.memory.update(-2){it}}.isFailure)
                store.skills.update(0){it.copy(entries=listOf(example))}
                assertEquals(example,KnowledgeStore {dir}.current().skills.single())
            }
            assertEquals("bad",file.readText())
        }
    }
}
