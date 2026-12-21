package com.alky.aide

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class RemoteChatTest {
    @Test fun addressRules() {
        assertEquals("https://host/path", bridgeAddress("https://host/path/"))
        assertEquals("http://localhost:8765", bridgeAddress("http://localhost:8765"))
        listOf("http://remote.host", "http://127.0.0.1.evil", "https://user@host",
            "https://host/path?token=secret").forEach { assertFails { bridgeAddress(it) } }
    }

    @Test fun undoAndThreadIsolation() {
        val chat = MobileChat(null, null, ChatBook(), { false }) {}
        val job = CoroutineScope(Dispatchers.Unconfined)
        val doc = Document("Main.kt", "fun main() {}")
        chat.draft("/file")
        chat.send(job, doc)
        val first = chat.thread.turns.single()
        assertTrue(first.answer.contains("Main.kt"))
        chat.newThread(0)
        chat.undo(job, 0)
        assertTrue(chat.thread.turns.single().undone)
        chat.select(1)
        assertFalse(chat.thread.turns.single().undone)
        chat.draft("draft")
        chat.attach(Reference("Main.kt · 1–1", doc.text))
        val snapshot = Json.encodeToString(ChatBook.serializer(), chat.book)
        assertEquals(chat.book, Json.decodeFromString<ChatBook>(snapshot))
        job.cancel()
    }

    @Test fun mergedCommitLanesAndRename() {
        val graph = CommitGraph()
        val merge = graph.node("C", "merge", "", listOf("A", "B"), listOf("main"), 1)
        val first = graph.node("A", "", "", listOf("base"), emptyList(), 1)
        val second = graph.node("B", "", "", listOf("base"), emptyList(), 1)
        assertEquals(merge.after, first.before)
        assertEquals(listOf("base"), second.after)
        assertTrue(second.hasChild)
        assertEquals("R", gitLetter("重命名"))
        assertEquals("Demo.kt · 2–3", attachmentLabel("Demo.kt", "a\nb\nc", 2, 5, true))
    }
}
