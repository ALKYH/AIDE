package com.alky.aide

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonObject

/** A single interactive lease. Output never enters the conversation or model history. */
internal class RemoteTerminal(private val transport: BridgeTransport) {
    private val writes = Channel<JsonObject>(128)

    fun input(bytes: String) = writes.trySend(params("bytes" to bytes)).isSuccess
    fun resize(cols: Int, rows: Int) = writes.trySend(params("cols" to cols.toString(), "rows" to rows.toString())).isSuccess

    suspend fun run(key: String, cols: Int, rows: Int, ready: () -> Unit, receive: (String) -> Unit): String {
        val ticket = transport.post("terminalOpen", params("key" to key, "cols" to cols.toString(),
            "rows" to rows.toString())).value("id")
        check(ticket.isNotEmpty()) { "主机未返回会话" }
        val id = params("id" to ticket)
        try {
            return coroutineScope {
                val writer = launch {
                    for (write in writes) transport.post("terminalWrite", JsonObject(id + write))
                }
                ready()
                var reply: JsonObject
                do {
                    reply = transport.post("terminalRead", id)
                    reply.value("bytes").takeIf { it.isNotEmpty() }?.let(receive)
                } while (reply.value("end") != "true")
                writer.cancel()
                reply.value("exit")
            }
        } finally {
            writes.close()
            withContext(NonCancellable) {
                withTimeoutOrNull(3500) { runCatching { transport.post("terminalClose", id) } }
            }
        }
    }
}
