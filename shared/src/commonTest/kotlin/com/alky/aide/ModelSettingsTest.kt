package com.alky.aide

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

class ModelSettingsTest {
    @Test fun framingIgnoresRepeatedMetadataAndHandlesUtf8Splits() {
        val events = ModelLines()
        val line = "data: " + """{"choices":[{"delta":{"content":"答"}}],"extra":"${"x".repeat(2048)}"}""" + "\r\n\r\n"
        val bytes = line.encodeToByteArray()
        repeat(1024) { events.feed(bytes, bytes.size) {} }
        ("data: " + """{"choices":[{"delta":{"content":"案"}}]}""" + "\n\ndata: [DONE]").encodeToByteArray()
            .forEach { events.feed(byteArrayOf(it), 1) {} }
        assertEquals("答".repeat(1024) + "案", events.finish {}.value("text"))
    }

    @Test fun largeReplyAndTruncatedSuffix() {
        val result = ChatResponse()
        var visible = ""
        val long = "答".repeat(140000)
        result.accept("""{"choices":[{"delta":{"content":"$long"}}]}""") { visible = it }
        assertFailsWith<IllegalStateException> {
            result.accept("""{"choices":[{"delta":{"content":"尾"},"finish_reason":"length"}]}""") { visible = it }
        }
        assertEquals(long + "尾", visible)
    }

    private class Store : SecretStore {
        val saved = mutableMapOf<String, Pair<String, String>>()
        var writable = true
        override fun read(slot: String, endpoint: String) = saved[slot]?.takeIf { it.first == endpoint }?.second.orEmpty()
        override fun save(slot: String, endpoint: String, secret: String): Boolean {
            if (!writable) return false
            if (secret.isBlank()) saved.remove(slot) else saved[slot] = endpoint to secret
            return true
        }
    }

    private class FakeHttp(val steps: Int = 0) : ModelHttp {
        val requests = mutableListOf<JsonObject>()
        override suspend fun models(endpoint: String, key: String) = listOf("model")
        override suspend fun reply(profile: DirectProfile, key: String, payload: JsonObject, output: (String) -> Unit): JsonObject {
            requests.add(payload)
            if (requests.size <= steps) return buildJsonObject {
                put("text", "")
                put("calls", buildJsonArray {
                    add(buildJsonObject {
                        put("id", "plan-${requests.size}")
                        put("type", "function")
                        put("function", params("name" to "update_plan", "arguments" to
                            params("steps" to "completed ${requests.size}").toString()))
                    })
                })
            }
            return params("text" to "reply")
        }
    }

    @Test fun finalAnswerIsSavedBeforeReleasingBackgroundTime() {
        val states = mutableListOf<String>()
        val chat = MobileChat(null, null, ChatBook(), { false }) {}
        chat.services = MobileServices(FakeHttp(), Store()) { states.add(it) }
        chat.checkpoint = { states.add(chat.thread.turns.last().answer) }
        chat.use("direct", DirectProfile(modelEndpoint("https://example.org"), "model"))
        chat.draft("run")
        chat.send(CoroutineScope(Dispatchers.Unconfined), null)
        assertEquals(listOf("running", "reply", "done"), states)
    }

    @Test fun continuedToolCallsCompleteAfterLegacyRequestLimit() {
        val http = FakeHttp(64)
        val chat = MobileChat(null, null, ChatBook(), { false }) {}
        chat.services = MobileServices(http, Store())
        chat.use("direct", DirectProfile(modelEndpoint("https://example.org"), "model"))
        chat.draft("continue")
        chat.send(CoroutineScope(Dispatchers.Unconfined), null)
        assertEquals(65, http.requests.size)
        val turn = chat.thread.turns.single()
        assertEquals(listOf("completed 64"), turn.steps)
        assertEquals("reply", turn.answer)
    }

    @Test fun addressesAndCredentials() {
        val target = "https://host/v1/chat/completions"
        for (raw in listOf("https://host", "https://host/v1/", target)) assertEquals(target, modelEndpoint(raw))
        for (raw in listOf("https://host/../v1", "https://host/v1/responses", "https://host?key=abc",
            "http://host/v1", "https://key@host")) assertFails { modelEndpoint(raw) }
        val store = Store()
        val services = MobileServices(FakeHttp(), store)
        services.set("model", target, "private", true)
        assertEquals("", services.secret("workspace", target, true))
        assertEquals("", services.secret("model", "https://host/v2/chat/completions", true))
        val restored = MobileServices(FakeHttp(), store)
        assertEquals("private", restored.secret("model", target, true))
        restored.set("model", target, "session", false, wasSaved = true)
        assertTrue(store.saved.isEmpty())
        assertEquals("session", restored.secret("model", target, false))
        store.writable = false
        assertFails { restored.set("model", target, "bad", true) }
        assertEquals("session", restored.secret("model", target, true))
        restored.forgetMemory("model")
        assertEquals("", restored.secret("model", target, true))
    }

    @Test fun settingsAndDraftRoundTrip() {
        val profile = DirectProfile(modelEndpoint("https://example.org"), "one", listOf("two"), true, true)
        val prefs = MobilePreferences(direct = profile, nativeGlass = false, launch = "Output")
        assertEquals(prefs, Json.decodeFromString<MobilePreferences>(Json.encodeToString(MobilePreferences.serializer(), prefs)))
        assertEquals(MobilePreferences(font = 20), Json.decodeFromString<MobilePreferences>("""{"font":20}"""))
        val chat = MobileChat(null, null, ChatBook(), { false }) {}
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val http = FakeHttp()
        chat.services = MobileServices(http, Store())
        chat.draft("hi")
        chat.attach(Reference("Demo.kt", "my-code"))
        chat.send(scope, null)
        assertEquals("hi", chat.thread.draft)
        chat.use("direct", profile)
        chat.send(scope, null)
        assertTrue(chat.thread.turns.isEmpty())
        chat.services!!.set("model", profile.endpoint, "private-key", true)
        chat.model("two")
        chat.send(scope, null)
        assertEquals("two", http.requests.single().value("model"))
        assertTrue("my-code" in http.requests.single().toString())
        chat.draft("later")
        chat.attach(Reference("B.kt", "secret-draft"))
        chat.configure(chat.options.copy(drafts = false, tools = false, instruction = "answer briefly"))
        chat.retry(scope, null, chat.thread.turns.first())
        assertEquals("later", chat.thread.draft)
        assertEquals("B.kt", chat.thread.reference?.label)
        val saved = Json.encodeToString(ChatBook.serializer(), chat.book.forStorage())
        for (secret in listOf("later", "secret-draft", "private-key")) assertFalse(secret in saved)
        assertTrue("my-code" in saved)
        assertFalse("tools" in http.requests.last())
        assertTrue("answer briefly" in http.requests.last().toString())
        chat.use("direct", profile.copy(endpoint = modelEndpoint("https://other.host"), needsKey = false))
        chat.draft("another service")
        chat.attach(null)
        chat.send(scope, null)
        assertFalse("my-code" in http.requests.last().toString())
        assertEquals(3, http.requests.last().getValue("messages").jsonArray.size)
        chat.clearHistory()
        assertTrue(chat.thread.turns.isEmpty())
        assertFalse(chat.options.drafts)
        scope.cancel()
    }

    @Test fun streamAndPermissions() {
        val result = ChatResponse()
        result.accept("""{"choices":[{"delta":{"content":"hi","tool_calls":[{"index":0,"id":"a","function":{"name":"list_"}}]},"finish_reason":null}]}""") {}
        assertFails { result.finish {} }
        result.accept("""{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"files","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""") {}
        assertEquals("list_files", result.finish {}.getValue("calls").jsonArray.single().jsonObject.getValue("function").jsonObject.value("name"))
        val options = ChatOptions(write = false, tasks = false)
        assertEquals(setOf("list_files", "read_file", "ask_user", "update_plan"), options.allowed(false, true))
        val allowed = options.allowed(true, true)
        assertTrue("git_diff" in allowed)
        assertFalse("run_task" in allowed)
        assertTrue(options.copy(tools = false).allowed(true, true).isEmpty())
    }
}
