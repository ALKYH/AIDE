package com.alky.aide

internal data class ChatAttachment(val path: String, val from: Int, val until: Int, val version: String,
    val label: String) : java.io.Serializable {
    val displayLabel: String get() = path.substringAfterLast('/') + label.removePrefix(path)

    fun excerpt(source: String): String {
        check(chatDigest(source) == version) { "$path 已变化，请重新选择附件" }
        return source.substring(from, until).take(12000)
    }
    companion object {
        fun capture(path: String, source: String, from: Int = 0, until: Int = source.length,
                    selection: Boolean = from != 0 || until != source.length): ChatAttachment {
            val label = attachmentLabel(path,source,from,until,selection)
            return ChatAttachment(path, from, until, chatDigest(source), label)
        }
    }
}
