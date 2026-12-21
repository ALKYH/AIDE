package com.alky.aide

import kotlinx.coroutines.*
import kotlin.test.*
import kotlin.io.encoding.Base64

class BridgeIntegrationTest {
    private val address = "http://127.0.0.1:18765"
    private val remote = appleRemote(address, "test-only-on-ephemeral-worktree")

    @Test fun directChatWithoutDevelopmentHost() = runBlocking {
        val url = "http://127.0.0.1:18766/v1"
        val profile = DirectProfile(modelEndpoint(url), "fixture-other", needsKey = true)
        val models = AppleModelHttp.models(url, "fixture-key")
        assertEquals(listOf("fixture-model", "fixture-other"), models)
        assertFails { AppleModelHttp.models(url, "wrong") }
        val services = MobileServices(AppleModelHttp, object : SecretStore {
            override fun read(slot: String, endpoint: String) = ""
            override fun save(slot: String, endpoint: String, secret: String) = secret.isEmpty()
        })
        val fs = okio.FileSystem.SYSTEM
        val root = okio.FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "aide-direct-${kotlin.random.Random.nextLong()}"
        val files = AppleProjectFiles(root)
        val chat = MobileChat(null, null, ChatBook(), { false }) {}
        chat.services = services
        chat.localFiles = files
        chat.use("direct", profile)
        suspend fun idle() = withTimeout(12000) { while (chat.active) delay(20) }
        fun ask(text: String) {
            chat.draft(text)
            chat.send(this, null)
        }
        try {
            files.save("Main.kt", "val value = 42", null)
            ask("hi")
            assertEquals("hi", chat.thread.draft)
            assertTrue(chat.thread.turns.isEmpty())
            services.set("model", profile.endpoint, "fixture-key", false)
            ask("hi")
            withTimeout(6000) { while (chat.active && chat.thread.turns.last().answer != "first ") delay(15) }
            assertTrue(chat.active)
            chat.draft("more")
            chat.supplement()
            idle()
            assertEquals(listOf("more"), chat.thread.turns.last().supplements)
            assertTrue(chat.thread.turns.last().answer.endsWith("first answer 4"))
            ask("direct-read")
            withTimeout(6000) { while (chat.active && chat.review == null) delay(20) }
            requireNotNull(chat.review).decision.complete(true)
            idle()
            assertTrue("val value = 42" in chat.thread.turns.last().answer)
            chat.configure(chat.options.copy(read = false))
            ask("direct-read")
            idle()
            assertTrue(chat.thread.turns.last().receipts.single().failed)
            chat.configure(chat.options.copy(context = 0, instruction = "test", tools = false,
                stream = false, maxTokens = 512, temperature = 0.2))
            ask("plain")
            idle()
            assertEquals("[3, 0.2, 512, []]", chat.thread.turns.last().answer)
            chat.configure(ChatOptions())
            ask("partial-test")
            idle()
            assertTrue(chat.thread.turns.last().error.isNotEmpty())
            ask("cancel")
            chat.stop()
            idle()
            assertEquals("已停止", chat.thread.turns.last().error)
            ask("create-test")
            withTimeout(6000) { while (chat.active && chat.review == null) delay(20) }
            requireNotNull(chat.review).decision.complete(true)
            idle()
            assertEquals("class Created", files.read("Created.kt"))
            chat.undo(this, chat.thread.turns.lastIndex)
            withTimeout(6000) { while (chat.active && chat.review == null) delay(20) }
            requireNotNull(chat.review).decision.complete(true)
            idle()
            assertFalse("Created.kt" in files.list())
            val archive = AppleArchive(root / "private")
            archive.save("test", chat.book)
            assertEquals(chat.book, archive.load("test"))
        } finally {
            fs.deleteRecursively(root)
        }
    }

    @Test fun interactiveTerminal() = runBlocking {
        assertTrue(remote.info().terminal)
        val shell = remote.terminal()
        suspend fun send(text: String) = assertTrue(shell.input(Base64.encode(text.encodeToByteArray())))
        val transcript = StringBuilder()
        withTimeout(30000) {
            val done = async {
                shell.run("test-terminal-only-ephemeral-session", 80, 24, {
                    assertTrue(shell.resize(93, 29))
                }) { transcript.append(Base64.decode(it).decodeToString()) }
            }
            suspend fun see(marker: String) {
                while (!transcript.contains(marker)) {
                    if (done.isCompleted) fail("early shell exit " + done.await() + " " + transcript)
                    delay(25)
                }
            }
            send("stty -echo; stty size; x=42; read -p 'number: ' n; echo sum=$((x+n))\n")
            see("29 93")
            see("number: ")
            send("8\n")
            see("sum=50")
            send("echo interruptible; sleep 30\n")
            see("interruptible")
            send("\u0003")
            delay(250)
            send("echo alive-\$x; exit 0\n")
            see("alive-42")
            done.await()
        }
        Unit
    }

    @Test fun remoteDevelopmentLoop() = runBlocking {
        assertFails { appleRemote(address, "bad-test-only-on-ephemeral-worktree").info() }
        assertEquals("fixture", remote.info().project)
        assertEquals(listOf("Main.kt"), remote.list())
        val name = "Main.kt"
        val initial = remote.read(name)
        val edited = initial.replace("hello", "edited")
        remote.save(name, edited, initial)
        assertFails { remote.save(name, "stale", initial) }
        assertEquals("修改", remote.git().changes.single().worktree)
        assertTrue(diffLines(remote.diff(name)).any { it.sign == '+' && "edited" in it.text })
        assertEquals("修改", remote.git("stage", name).changes.single().index)
        assertTrue("edited" in remote.diff(name, staged = true))
        assertNull(remote.git("unstage", name).changes.single().index)
        remote.git("stage", name)
        val node = remote.git("commit", "mobile edit").commits.first()
        assertEquals("mobile edit", node.title)
        assertTrue("edited" in remote.diff(commit = node.id))
        remote.git("push", "origin")
        remote.git("fetch", "origin")
        remote.git("pull", "origin")
        assertEquals("feature", remote.git("branch", "feature").branch)
        remote.save("src/Other.kt", "class Other", null)
        val stash = remote.git("stash", "temporary").stashes.single()
        assertEquals("main", remote.git("switch", "main").branch)
        remote.git("apply", stash.id)
        assertEquals("class Other", remote.read("src/Other.kt"))
        assertTrue("TEST_OK" in remote.execute("test") {})
        assertFails { remote.execute("fail") {} }
        assertFails { remote.execute("not-allowed") {} }
        val output = mutableListOf<String>()
        val response = remote.chat("fixture-model", listOf(params("role" to "user", "content" to "hi"))) { output.add(it) }
        assertTrue("first " in output)
        assertEquals("first answer 2", response.value("text"))
        val chat = MobileChat(remote, remote.info(), ChatBook(), { false }) {}
        suspend fun awaitIdle() = withTimeout(20000) { while (chat.active) delay(30) }
        suspend fun decide(allow: Boolean) {
            withTimeout(10000) {
                while (chat.review == null && chat.active) delay(30)
                requireNotNull(chat.review) { chat.thread.turns.last().error }.decision.complete(allow)
            }
            awaitIdle()
        }
        chat.draft("hi")
        chat.send(this, null)
        awaitIdle()
        chat.draft("follow up")
        chat.send(this, null)
        awaitIdle()
        assertEquals("first answer 4", chat.thread.turns.last().answer)
        chat.configure(ChatOptions(stream = false, context = 0, tools = false, temperature = 0.5, maxTokens = 1024))
        chat.testHost("fixture-model")
        chat.draft("plain")
        chat.send(this, null)
        awaitIdle()
        assertEquals("[2, 0.5, 1024, []]", chat.thread.turns.last().answer)
        chat.configure(ChatOptions())
        chat.draft("tool-test")
        chat.send(this, null)
        decide(true)
        assertTrue("TEST_OK" in chat.thread.turns.last().answer)
        chat.draft("tool-test")
        chat.send(this, null)
        decide(false)
        assertTrue(chat.thread.turns.last().receipts.single().failed)
        remote.save(name, initial, edited)
        chat.draft("edit-test")
        chat.send(this, null)
        decide(true)
        assertTrue("changed" in remote.read(name))
        chat.undo(this, chat.thread.turns.lastIndex)
        decide(true)
        assertEquals(initial, remote.read(name))
        chat.draft("create-test")
        chat.send(this, null)
        decide(true)
        assertTrue("Created.kt" in remote.list())
        chat.undo(this, chat.thread.turns.lastIndex)
        decide(true)
        assertFalse("Created.kt" in remote.list())
        chat.draft("ask-test")
        chat.send(this, null)
        withTimeout(10000) {
            while (chat.question == null && chat.active) delay(30)
            requireNotNull(chat.question).response.complete("Main.kt")
        }
        awaitIdle()
        assertTrue("Main.kt" in chat.thread.turns.last().answer)
        assertEquals(PlanStatus.Active, planSteps(chat.thread.turns.last().steps).single().status)
        chat.draft("before task")
        chat.runTask(this, "test")
        awaitIdle()
        assertEquals("before task", chat.thread.draft)
        assertTrue("TEST_OK" in chat.thread.turns.last().receipts.single().text)
        // Execute the exact source edited via the iOS file adapter on the JDK host.
        remote.save("Hello.java", """class Hello { public static void main(String[] a) {
            System.out.println("built from iOS");
        } }""", null)
        assertTrue("built from iOS" in remote.execute("java") {})
        val running = launch { remote.execute("long") {} }
        delay(900)
        running.cancelAndJoin()
        delay(450)
        assertTrue("TEST_OK" in remote.execute("test") {})
    }
}
