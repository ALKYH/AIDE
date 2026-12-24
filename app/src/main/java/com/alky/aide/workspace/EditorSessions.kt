package com.alky.aide

internal class EditorSession(var text:String){
    val edits=EditHistory()
    val viewport=EditorViewport()
}

// One in-memory cache per project. Never restore an undo stack over newer content.
internal class EditorSessions(private val maxFiles:Int=8,private val maxChars:Long=4_000_000){
    private val pages=linkedMapOf<String,EditorSession>()

    fun open(path:String,text:String):EditorSession {
        val page=pages.remove(path)?.takeIf {it.text==text} ?: EditorSession(text)
        pages[path]=page
        var chars=pages.values.sumOf {it.text.length.toLong()+it.edits.historyChars()}
        val oldest=pages.values.iterator()
        while(pages.size>1 && (pages.size>maxFiles || chars>maxChars)){
            val removed=oldest.next()
            chars-=removed.text.length+removed.edits.historyChars()
            oldest.remove()
        }
        return page
    }

    fun forget(path:String){
        pages.keys.removeAll {it==path || it.startsWith("$path/")}
    }
}
