package com.alky.aide

import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path

/** Separate from Documents, which is exposed to the Files app. No bearer tokens are stored. */
internal class AppleArchive(private val directory: Path) : ConversationArchive {
    private val lock = Mutex()
    private val fs = FileSystem.SYSTEM
    private val format = Json { ignoreUnknownKeys = true }
    private fun path(id: String) = directory / (id.encodeUtf8().sha256().hex() + ".json")

    override suspend fun load(id: String) = withContext(Dispatchers.Default) {
        val file = path(id)
        if (!fs.exists(file)) ChatBook() else fs.read(file) {
            format.decodeFromString<ChatBook>(readUtf8())
        }
    }

    override suspend fun save(id: String, book: ChatBook) = withContext(Dispatchers.Default) {
        lock.withLock {
            fs.createDirectories(directory)
            val file = path(id)
            val temp = directory / (file.name + ".new")
            fs.write(temp) { writeUtf8(format.encodeToString(ChatBook.serializer(), book)) }
            fs.atomicMove(temp, file)
        }
    }
}
