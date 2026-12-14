package com.alky.aide

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.icu.text.BreakIterator
import android.net.Uri
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import io.noties.markwon.core.spans.CodeBlockSpan
import android.text.style.CharacterStyle
import android.util.TypedValue
import android.view.accessibility.AccessibilityManager
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.*
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TableAwareMovementMethod
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tasklist.TaskListPlugin
import io.noties.markwon.html.HtmlPlugin
import io.noties.markwon.image.ImagesPlugin
import io.noties.markwon.image.network.NetworkSchemeHandler
import io.noties.markwon.linkify.LinkifyPlugin
import io.noties.markwon.movement.MovementMethodPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

internal class ReplyReveal(val thread:String,val offset:Int,val live:Boolean=false) {
    val created=SystemClock.uptimeMillis()
    val partial=MutableStateFlow("")
    var claimed=false
}
internal val LocalReplyReveal=compositionLocalOf<ReplyReveal?> {null}

@Composable internal fun rememberChatMarkdown():Markwon {
    val context=LocalContext.current
    val colors=MaterialTheme.colorScheme
    val locate by rememberUpdatedState(LocalTimeline.current?.locate)
    return remember(context,colors){
        Markwon.builder(context)
            .usePlugin(HtmlPlugin.create())
            .usePlugin(TablePlugin.create(context))
            .usePlugin(TaskListPlugin.create(context))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(LinkifyPlugin.create(android.text.util.Linkify.WEB_URLS or android.text.util.Linkify.EMAIL_ADDRESSES))
            .usePlugin(ImagesPlugin.create {it.addSchemeHandler(NetworkSchemeHandler.create())})
            .usePlugin(MovementMethodPlugin.create(TableAwareMovementMethod.create()))
            .usePlugin(object:AbstractMarkwonPlugin(){
                override fun configureTheme(builder:MarkwonTheme.Builder){
                    builder.linkColor(colors.primary.toArgb()).blockQuoteColor(colors.primary.toArgb())
                        .codeBackgroundColor(colors.surfaceContainerHigh.toArgb())
                        .codeBlockBackgroundColor(colors.surfaceContainerHigh.toArgb()).codeTextColor(colors.onSurface.toArgb())
                }
                override fun configureConfiguration(builder:MarkwonConfiguration.Builder){
                    builder.linkResolver {view,address->
                        val uri=Uri.parse(if(address.startsWith("www.",true)) "https://"+address else address)
                        val target=chatFileLocation(Uri.decode(address))
                        when {
                            target!=null -> locate?.invoke(target)
                            uri.scheme?.lowercase() in setOf("http","https") && !uri.host.isNullOrBlank() ||
                                uri.scheme.equals("mailto",true) -> {
                                val intent=Intent(if(uri.scheme.equals("mailto",true))Intent.ACTION_SENDTO else Intent.ACTION_VIEW,uri)
                                runCatching {view.context.startActivity(intent)}.onFailure {
                                    android.widget.Toast.makeText(view.context,"没有可打开此链接的应用",android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
            }).build()
    }
}

// Explicit line references are common in assistant replies, including inline code.
private val plainFileRef=Regex("""(?<![\w:/.-])(?:[\p{L}\p{N}_.-]+/)*[\p{L}\p{N}_.-]+\.[\w]+(?::\d+|#L\d+)(?![\w])""")
internal fun chatFileLocation(address:String):ReviewLocation? {
    val match=Regex("""^([^?#:]+?)(?:(?::|#L)([1-9]\d*))?$""").matchEntire(address) ?: return null
    val path=match.groupValues[1].removePrefix("./")
    if(path.startsWith('/') || '\\' in path || path.any(Char::isISOControl) ||
        path.split('/').any {it.isBlank() || it==".." || it=="."})return null
    val line=match.groupValues[2]
    return ReviewLocation(path,if(line.isEmpty())1 else line.toIntOrNull() ?: return null)
}

internal fun linkProjectReferences(content:Spanned,open:(ReviewLocation)->Unit):Spanned {
    val hits=plainFileRef.findAll(content).iterator()
    if(!hits.hasNext())return content
    val result=SpannableStringBuilder(content)
    hits.forEach { hit ->
        val start=hit.range.first
        val end=hit.range.last+1
        val target=chatFileLocation(hit.value) ?: return@forEach
        if(result.getSpans(start,end,ClickableSpan::class.java).isEmpty() &&
            result.getSpans(start,end,CodeBlockSpan::class.java).isEmpty()){
            result.setSpan(object:ClickableSpan(){
                override fun onClick(widget:android.view.View){open(target)}
            },start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    return result
}

private class InkFade(private val opacity:Float):CharacterStyle(){
    override fun updateDrawState(paint:TextPaint){paint.alpha=(paint.alpha*opacity).toInt()}
}

@Composable internal fun AssistantReply(body:String,renderer:Markwon,marker:ReplyReveal?=null){
    val context=LocalContext.current
    val touch=LocalTouch.current
    val animate=remember(marker){
        val access=context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        marker!=null && !marker.claimed && (marker.live || SystemClock.uptimeMillis()-marker.created<1400) &&
            ValueAnimator.areAnimatorsEnabled() && !access.isTouchExplorationEnabled
    }
    val locate by rememberUpdatedState(LocalTimeline.current?.locate)
    val latestBody by rememberUpdatedState(body)
    val document by produceState<Spanned?>(null,renderer){
        // Parse the complete available document once per network batch. Frames reuse its spans.
        snapshotFlow {latestBody}.conflate().collect {source->
            value=withContext(Dispatchers.Default){synchronized(renderer){linkProjectReferences(renderer.toMarkdown(source)){locate?.invoke(it)}}}
        }
    }
    val styled=document ?: return
    var end by remember(marker){mutableIntStateOf(0)}
    var fadedFrom by remember(marker){mutableIntStateOf(0)}
    var softFrom by remember(marker){mutableIntStateOf(0)}
    LaunchedEffect(styled,marker){
        if(!animate)return@LaunchedEffect
        marker?.claimed=true
        end=end.coerceAtMost(styled.length)
        val first=end
        val count=styled.length-first
        if(count>0){
            val boundaries=BreakIterator.getCharacterInstance().apply {setText(styled.toString())}
            val started=SystemClock.uptimeMillis()
            val duration=(count*18L).coerceIn(65L,1500L)
            while(end<styled.length){
                val elapsed=(SystemClock.uptimeMillis()-started).coerceAtMost(duration)
                val at=(first+(elapsed*count/duration).toInt()).coerceAtLeast(end+1)
                softFrom=fadedFrom.coerceAtMost(end)
                fadedFrom=end
                end=if(at>=styled.length)styled.length else boundaries.following(at-1)
                touch?.play(TouchCue.Type)
                delay(32)
            }
        }
        softFrom=fadedFrom.coerceAtMost(end)
        fadedFrom=end
        delay(32)
        softFrom=end
    }
    val visible=if(animate)end.coerceAtMost(styled.length) else styled.length
    val text=remember(styled,visible,fadedFrom,softFrom,animate){
        if(!animate || (visible==styled.length && softFrom>=visible))styled
        else SpannableStringBuilder(styled,0,visible).apply {
            if(softFrom<fadedFrom.coerceAtMost(visible))setSpan(InkFade(.76f),softFrom,fadedFrom.coerceAtMost(visible),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if(fadedFrom<visible)setSpan(InkFade(.44f),fadedFrom,visible,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    val style=MaterialTheme.typography.bodyLarge
    val density=LocalDensity.current
    val px=with(density){style.fontSize.toPx()}
    val ink=MaterialTheme.colorScheme.onSurface.toArgb()
    AndroidView(factory={ctx->TextView(ctx).apply {
        includeFontPadding=false
        setTextIsSelectable(true)
        setLineSpacing(0f,1.13f)
    }},modifier=Modifier.fillMaxWidth(),update={view->
        if(view.currentTextColor!=ink)view.setTextColor(ink)
        if(view.textSize!=px)view.setTextSize(TypedValue.COMPLEX_UNIT_PX,px)
        if(view.tag!==text){
            renderer.setParsedMarkdown(view,text)
            view.tag=text
        }
    })
}
