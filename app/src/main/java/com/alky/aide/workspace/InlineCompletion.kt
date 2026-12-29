package com.alky.aide

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import kotlinx.coroutines.*

/** A provider lives only as long as its project, model, permissions and mode. */
class InlineCodeSource(
    val suggest:suspend (String,Int,(String)->Unit)->String
)

private data class Ghost(val text:String,val at:Int,val insert:String)

/** Confine state to the editor scope. Network callbacks can arrive on any thread. */
class InlineCodeSession(private val scope:CoroutineScope,private val provider:InlineCodeSource){
    private var ghost by mutableStateOf<Ghost?>(null)
    private var job:Job?=null
    private var generation=0L
    private var composing=false

    fun clear(){
        generation++
        job?.cancel()
        job=null
        composing=false
        ghost=null
    }

    fun visible(value:TextFieldValue):String {
        val item=ghost ?: return ""
        return if(value.selection.collapsed && value.composition==null && value.selection.start==item.at &&
            value.text==item.text)item.insert else ""
    }

    fun edit(before:TextFieldValue,after:TextFieldValue){
        if(before==after)return
        val previous=visible(before)
        val changed=before.text!=after.text
        val committed=composing && after.composition==null
        val imeActive=after.composition!=null && (changed || composing)
        clear()
        composing=imeActive
        if(!after.selection.collapsed || after.composition!=null || (!changed && !committed))return
        val text=after.text
        val at=after.selection.start
        if(at==0)return
        val added=at-before.selection.min
        // Matching typed characters consume the existing suggestion without a round trip.
        if(previous.isNotEmpty() && added in 1..previous.length && text.length==before.text.length+added &&
            text.regionMatches(before.selection.start,previous,0,added) &&
            text.regionMatches(0,before.text,0,before.selection.start) &&
            text.regionMatches(at,before.text,before.selection.start,before.text.length-before.selection.start)){
            val rest=previous.drop(added)
            if(rest.isNotBlank())ghost=Ghost(text,at,rest)
            return
        }
        if(!committed && (added<=0 || added>128))return
        val stamp=generation
        val wait=when(text[at-1]){
            '\n','.', '(', '{', '=', '+', '*', '/'->115L
            ' ', '\t'->155L
            else->190L
        }
        job=scope.launch {
            delay(wait)
            try {
                val result=provider.suggest(text,at){part->
                    scope.launch {
                        if(stamp==generation && part.isNotBlank())ghost=Ghost(text,at,part)
                    }
                }
                ensureActive()
                if(stamp==generation){
                    generation++ // queued stream callbacks may no longer replace the final text
                    ghost=if(result.isNotBlank())Ghost(text,at,result) else null
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){
                if(stamp==generation){generation++;ghost=null}
            }
        }
    }

    /** Return a single normal edit. A partial acceptance leaves the remainder local. */
    fun accept(value:TextFieldValue,oneLine:Boolean):TextFieldValue? {
        val insertion=visible(value)
        if(insertion.isEmpty())return null
        val at=value.selection.start
        val count=if(oneLine)firstLineLength(insertion) else insertion.length
        val text=value.text.replaceRange(at,at,insertion.take(count))
        clear()
        val rest=insertion.drop(count)
        if(rest.isNotBlank())ghost=Ghost(text,at+count,rest)
        return TextFieldValue(text,TextRange(at+count))
    }
}

fun firstLineLength(text:String):Int {
    val start=text.indexOfFirst {!it.isWhitespace()}
    if(start<0)return text.length
    val newline=text.indexOf('\n',start)
    return if(newline==-1)text.length else newline+1
}

@Composable internal fun rememberInlineCode(provider:InlineCodeSource?,viewport:EditorViewport):InlineCodeSession? {
    val scope=rememberCoroutineScope()
    val session=remember(provider,viewport){provider?.let {InlineCodeSession(scope,it)}}
    DisposableEffect(session){onDispose {session?.clear()}}
    return session
}

/** Source offsets, IME and clipboard all refer to the unmodified text. */
class GhostMapping(private val cursor:Int,private val size:Int):OffsetMapping {
    override fun originalToTransformed(offset:Int)=if(offset<=cursor)offset else offset+size
    override fun transformedToOriginal(offset:Int)=when {
        offset<=cursor->offset
        offset<=cursor+size->cursor
        else->offset-size
    }
}

// Style the source in place. Keep every delimiter and offset usable for IME,
// selection, diagnostics and inline suggestions, even in unfinished Markdown.
private val mdLine=Regex("""(?m)^[ \t]{0,3}(#{1,6}(?=[ \t]|$)|[>]|(?:[-+*]|\d{1,9}[.)])[ \t](?:\[[ xX]\](?=[ \t]|$))?|`{3,}|~{3,})""")
private val mdCode=Regex("""`[^`\r\n]+`""")
private fun markdownSource(source:AnnotatedString,dark:Boolean,accent:Color):TransformedText {
    val result=AnnotatedString.Builder(source)
    val marker=SpanStyle(color=accent,fontWeight=FontWeight.SemiBold)
    val heading=SpanStyle(color=accent,fontWeight=FontWeight.Bold)
    val code=SpanStyle(fontFamily=FontFamily.Monospace,color=if(dark)Color(0xffaccfff) else Color(0xff285d96))
    var fence:Char?=null
    mdLine.findAll(source.text).forEach {match->
        val start=match.range.first
        val end=match.range.last+1
        val first=match.groupValues[1][0]
        when{
            first=='`' || first=='~'->{
                if(fence==null || fence==first){
                    fence=if(fence==null)first else null
                    result.addStyle(marker,start,end)
                }
            }
            fence!=null->Unit
            first=='#'->result.addStyle(heading,start,source.text.indexOf('\n',start).let {if(it<0)source.length else it})
            else->result.addStyle(marker,start,end)
        }
    }
    mdCode.findAll(source.text).forEach {result.addStyle(code,it.range.first,it.range.last+1)}
    return TransformedText(result.toAnnotatedString(),OffsetMapping.Identity)
}

/** Keep only the current document. First line, final preview and dismissal
 * share its tokenization. Synthetic text is never included in the cache. */
class EditorSyntax(private val dark:Boolean,private val markdownAccent:Color?=null){
    private var input:AnnotatedString?=null
    private var cached:TransformedText?=null
    private val gray=SpanStyle(color=if(dark)Color(0xff959b99) else Color(0xff828986))

    fun render(source:AnnotatedString,cursor:Int,insert:String):TransformedText {
        val normal=if(source==input)checkNotNull(cached) else
            (markdownAccent?.let {markdownSource(source,dark,it)} ?: highlight(source,dark)).also {
                input=source
                cached=it
            }
        if(insert.isEmpty() || cursor !in 0..source.length)return normal
        val preview=buildAnnotatedString {
            append(normal.text,0,cursor)
            withStyle(gray){append(insert)}
            append(normal.text,cursor,source.length)
        }
        return TransformedText(preview,GhostMapping(cursor,insert.length))
    }
}

/** Do not count a virtual newline as a line of source. */
fun editorLineNumbers(layout:TextLayoutResult?,cursor:Int,insert:String):IntArray {
    val text=layout?.layoutInput?.text?.text.orEmpty()
    var number=0
    return IntArray(layout?.lineCount ?: 0){i->
        val start=layout!!.getLineStart(i)
        when {
            start==0->++number
            text.getOrNull(start-1)!='\n'->0
            start>cursor && start<=cursor+insert.length->0
            else->++number
        }
    }
}
