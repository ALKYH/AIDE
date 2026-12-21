package com.alky.aide

import androidx.compose.runtime.*

internal const val maxFileBytes = 256 * 1024

internal fun validFilename(name: String): Boolean =
    name.length in 1..96 && name.first() != '.' && name.trim() == name &&
        name.none { it.isISOControl() || it in "/\\:" } && name.encodeToByteArray().size <= 240

/** Paths are relative to the selected project. Each adapter validates its own namespace. */
internal interface ProjectFiles {
    suspend fun list(): List<String>
    suspend fun read(name: String): String
    suspend fun save(name: String, text: String, previous: String?)
    suspend fun removeCreated(edit: FileEdit)
}

internal class Document(val name: String, initial: String) {
    val history = EditHistory()
    var saved by mutableStateOf(initial)
        private set
    var text by mutableStateOf(initial)
        private set
    val dirty get() = text != saved

    fun edit(next: String) {
        history.record(text, next)
        text = next
    }
    fun undo() { text = history.undo(text) }
    fun redo() { text = history.redo(text) }

    suspend fun save(files: ProjectFiles) {
        val snapshot = text
        val previous = saved
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            files.save(name, snapshot, previous)
        }
        // An edit made while the disk write was pending must stay dirty.
        saved = snapshot
    }
}

internal fun localReply(document: Document, command: String): String {
    val query = command.removePrefix("/find ").trim()
    return when {
        command == "/file" -> with(document) {
            "$name · ${text.count { it == '\n' } + 1} 行 · ${if (dirty) "未保存" else "已保存"}"
        }
        command.startsWith("/find ") && query.isNotEmpty() ->
            findInText(document.name, document.text, query, 20).joinToString("\n") {
                "${it.line}:${it.column}  ${it.message}"
            }.ifEmpty { "当前文件没有匹配项" }
        else -> "本地命令模式，尚未连接模型。\n/file 查看文件信息\n/find 关键词 查找当前文件（最多 20 处）"
    }
}
