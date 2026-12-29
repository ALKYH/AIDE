package com.alky.aide

val messageSeparator=Regex("\n\n(?=(?:你|助手|工具) · )")
// Quote role-looking paragraphs inside Markdown without changing historical turn offsets.
private val quotedRole=Regex("\n\n(?=\u2063*(?:你|助手|工具) · )")
private val storedRole=Regex("\n\n\u2063(?=\u2063*(?:你|助手|工具) · )")
fun encodeChatLine(text:String)=text.replace(quotedRole,"\n\n\u2063")
data class ChatLine(val offset:Int,val text:String)
fun chatLines(transcript:String):List<ChatLine>{
    if(transcript.isEmpty())return emptyList()
    var offset=0
    return transcript.split(messageSeparator).map { line->ChatLine(offset,
        if('\u2063' in line)line.replace(storedRole,"\n\n") else line).also {offset+=line.length+2} }
}

data class ConversationRow(val offset:Int,val role:String,val body:String,val undoOffset:Int?)

// Owned by the current project's timeline. Switching panels can reuse the same immutable rows.
class ConversationRows {
    private var previous:String?=null
    private var all:List<ConversationRow> = emptyList()
    private var recent:List<ConversationRow> = emptyList()

    // Only the immutable lists are shared. A new append always allocates a
    // fresh list, so returning to a project cannot mutate its departing UI.
    fun snapshot(transcript:String):ConversationRows? {
        if(previous!==transcript || all.size<64)return null
        return ConversationRows().also {
            it.previous=previous
            it.all=all
            it.recent=recent
        }
    }

    fun read(transcript:String,onlyRecent:Boolean):List<ConversationRow>{
        if(previous!=transcript){
            // A complete record boundary is essential. Edits, replacements and
            // partial continuations must reparse, including quoted Markdown roles.
            val old=previous
            val base=if(!old.isNullOrEmpty() && transcript.length>old.length &&
                (transcript.startsWith("\n\n你 · ",old.length) ||
                 transcript.startsWith("\n\n助手 · ",old.length) ||
                 transcript.startsWith("\n\n工具 · ",old.length)) && transcript.startsWith(old)
            )old.length+2 else 0
            val messages=chatLines(transcript.substring(base))
            val ordered=ArrayList<ConversationRow>((if(base==0)0 else all.size)+messages.size)
            var turn:Int?=null
            if(base>0){
                // Keep the old snapshot immutable. Only the former tail can lose
                // its undo action when a tool or assistant extends its turn.
                ordered.addAll(all.asReversed())
                val tail=ordered.last()
                turn=tail.undoOffset
                if(turn!=null && !messages.first().text.startsWith("你 · "))
                    ordered[ordered.lastIndex]=tail.copy(undoOffset=null)
            }
            messages.forEachIndexed {index,(relative,message)->
                val offset=base+relative
                val role=message.substringBefore(" · ")
                if(role=="你")turn=offset
                val end=index==messages.lastIndex || messages[index+1].text.startsWith("你 · ")
                ordered.add(ConversationRow(offset,role,message.substringAfter(" · ",message),if(end)turn else null))
            }
            all=ordered.asReversed()
            val lastUser=all.indexOfFirst {it.role=="你"}
            recent=if(lastUser<0)all else all.subList(0,lastUser+1)
            previous=transcript
        }
        return if(onlyRecent)recent else all
    }
}

enum class PlanStatus(val label:String){Pending("待处理"),Active("进行中"),Done("已完成")}
data class PlanStep(val text:String,val status:PlanStatus)

fun planSteps(lines:List<String>):List<PlanStep> = lines.take(32).mapNotNull {raw->
    val line=raw.trimStart()
    val mark=line.substringBefore(" · ","")
    val status=when(mark){
        "✓","已完成","completed" -> PlanStatus.Done
        "进行中","inProgress","in_progress" -> PlanStatus.Active
        "待处理","pending" -> PlanStatus.Pending
        else -> return@mapNotNull if(line.isNotBlank())PlanStep(line.trimEnd(),PlanStatus.Pending) else null
    }
    val label=line.substringAfter(" · ").trim()
    if(label.isEmpty())null else PlanStep(label,status)
}

fun attachmentLabel(path: String, source: String, from: Int, until: Int, selection: Boolean): String {
    require(from in 0..until && until <= source.length)
    fun line(at: Int) = source.take(at).count { it == '\n' } + 1
    return if (selection) "$path · ${line(from)}–${line((until-1).coerceAtLeast(from))}" else path
}
