package com.alky.aide

import kotlin.test.*

class SharedModelTest {
    @Test fun dockRoutesShareTheAndroidOrderAndIcons() {
        assertEquals(listOf("工作区", "产出", "对话", "设置"), destinations.map { it.label })
        assertEquals(listOf(Page.Editor, Page.Output, Page.Chat, Page.Settings).map { it.tab }, destinations.map { it.tab })
        assertTrue(destinations.all { it.icon in glyphs })
        assertEquals(Page.Editor.tab, Page.Files.tab)
        assertEquals(Page.Editor.tab, Page.Git.tab)
    }

    @Test fun nestedFilesAndCollapsedSiblings() {
        val tree = indexDirectory(setOf("a.kt", "src/app/Main.kt", "src/lib/Core.kt", "src/Z.kt"))
        assertEquals(listOf("src", "a.kt"), tree.visible(emptySet()))
        val parents = directoryParents("src/app/Main.kt")
        assertEquals(listOf("src", "src/app"), parents)
        assertEquals(listOf("src", "src/app", "src/app/Main.kt", "src/lib", "src/Z.kt", "a.kt"),
            tree.visible(parents.toSet()))
        assertTrue("src/Z.kt" in tree.lastChildren)
    }

    @Test fun editAndUndoAtUtf16Column() {
        val source = "fun main() {\n    println(\"🍎 AIDE\")\n}"
        val hit = findInText("Main.kt", source, "aide", 1).single()
        assertEquals(2, hit.line)
        val edited = replaceAt(source, hit.line, hit.column, "aide", "KMP", ignoreCase = true)
        assertTrue("🍎 KMP" in edited)
        val history = EditHistory()
        history.record(source, edited)
        assertEquals(source, history.undo(edited))
        assertEquals(edited, history.redo(source))
        assertFalse(history.canUndo("other file"))
        assertFailsWith<IllegalArgumentException> {
            replaceAt(edited, hit.line, hit.column, "AIDE", "wrong")
        }
    }

    @Test fun roleLikeParagraphDoesNotCreateAnExtraTurn() {
        val body = "你好\n\n工具 · echo\n\n你 · text"
        val first = "你 · " + encodeChatLine(body) + "\n\n助手 · OK"
        val rows = ConversationRows()
        assertEquals(body, rows.read(first, false).last().body)
        val recent = rows.read("$first\n\n你 · next\n\n助手 · done", true)
        assertEquals(listOf("done", "next"), recent.map { it.body })
        assertEquals(first.length + 2, recent.first().undoOffset)
    }

    @Test fun localSearchUsesTheLiveDocument() {
        val doc = Document("Main.kt", "fun main() {}")
        doc.edit("fun main() {\n    println(42)\n}")
        assertTrue(localReply(doc, "/file").contains("未保存"))
        assertTrue(localReply(doc, "/find PRINT").startsWith("2:5"))
        doc.undo()
        assertFalse(doc.dirty)
        doc.redo()
        assertTrue(doc.dirty)
    }

    @Test fun workspaceRejectsPathsAndHiddenFiles() {
        assertTrue(validFilename("示例 01.kt"))
        listOf("", ".", "..", ".env", "a/b", "../a", "x\\y", "a\nb", "a ", "a".repeat(97))
            .forEach { assertFalse(validFilename(it), it) }
    }

    @Test fun highlighterKeepsOffsetsForCommentsAndEmoji() {
        val source = androidx.compose.ui.text.AnnotatedString("/* 示例 */ val greeting = \"☕\"")
        val result = highlight(source, dark = true)
        assertEquals(source.text, result.text.text)
        assertTrue(result.text.spanStyles.size >= 3)
        assertEquals(5, result.offsetMapping.originalToTransformed(5))
    }

    @Test fun planStatusAcrossBackends() {
        assertEquals(listOf(PlanStatus.Active, PlanStatus.Done), planSteps(
            listOf("in_progress · edit", "✓ · save")).map { it.status })
    }
}
