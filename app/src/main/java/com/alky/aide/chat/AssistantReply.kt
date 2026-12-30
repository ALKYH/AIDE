package com.alky.aide

import android.animation.ValueAnimator
import android.graphics.Typeface
import android.graphics.Canvas
import android.graphics.Path
import io.noties.markwon.ext.tables.TableSpan
import io.noties.markwon.ext.tables.TableRowSpan
import io.noties.markwon.core.spans.CodeSpan
import io.noties.markwon.core.spans.BlockQuoteSpan
import org.commonmark.node.Code
import org.commonmark.node.BlockQuote
import android.graphics.Paint
import android.text.Layout
import android.text.style.LineHeightSpan
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.IndentedCodeBlock
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.noties.markwon.ext.tables.TableTheme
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
import android.graphics.BlendMode
import kotlin.math.roundToInt
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import android.util.TypedValue
import android.view.accessibility.AccessibilityManager
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

internal class ReplyReveal(val thread:String,val offset:Int,val live:Boolean=false) {
    val created=SystemClock.uptimeMillis()
    val partial=MutableStateFlow("")
    var claimed=false
}
internal val LocalReplyReveal=compositionLocalOf<ReplyReveal?> {null}

// Keep Markwon's native layout, links, text selection and table hit testing.
// Geometry follows the measured lines, including font scaling and soft wraps.
private class ChatTextView(context:Context):TextView(context){
    private val shape=Path()
    private val backgroundInk=Paint(Paint.ANTI_ALIAS_FLAG)
    private val unit=resources.displayMetrics.density
    private var inline=emptyArray<CodeSpan>()
    private var tables=emptyArray<TableSpan>()
    private var pending:((Boolean)->Unit)?=null
    private var probe:Canvas?=null

    // A recycled row must never keep another message's selection, callbacks,
    // pending width probe or reveal clock. Retain only the reusable view and paint.
    fun resetDocument(){
        val spans=text as? Spanned
        spans?.getSpans(0,spans.length,TableRowSpan::class.java)?.forEach {it.invalidator(null)}
        pending=null
        reveal?.view=null
        reveal=null
        if(hasFocus())clearFocus()
        io.noties.markwon.image.AsyncDrawableScheduler.unschedule(this)
        tag=null
        inline=emptyArray()
        tables=emptyArray()
        text=""
        scrollTo(0,0)
    }

    fun submit(renderer:Markwon,document:Spanned,inlineColor:Int,source:String){
        if(tag===document)return
        tag=document
        // Install on measure, once the real text width is known. Markwon 4.6
        // initializes TableRowSpan cell layouts only on draw. Otherwise each
        // new paragraph below a table briefly collapses every row to one line.
        pending={fits->
            if(!fits){
                text=source
            }else{
                // Keep view-specific Markwon spans off the cached document.
                renderer.setParsedMarkdown(this,android.text.SpannableString(document))
            }
            decorate(inlineColor)
        }
        requestLayout()
    }

    override fun onMeasure(widthSpec:Int,heightSpec:Int){
        val install=pending
        if(install!=null){
            pending=null
            var fits=true
            val document=tag as Spanned
            val width=MeasureSpec.getSize(widthSpec)-compoundPaddingLeft-compoundPaddingRight
            if(width>0 && MeasureSpec.getMode(widthSpec)==MeasureSpec.EXACTLY){
                val rows=document.getSpans(0,document.length,TableRowSpan::class.java)
                if(rows.isNotEmpty()){
                    // A clipped, one-pixel strip supplies width without a full-size
                    // bitmap. No invalidator is attached before setParsedMarkdown.
                    val canvas=probe?.takeIf {it.width==width} ?: Canvas(android.graphics.Bitmap.createBitmap(
                        width,1,android.graphics.Bitmap.Config.ARGB_8888)).also {it.clipRect(0,0,0,0);probe=it}
                    // TextView applies its state colors at draw time. Markwon caches
                    // each cell's TextPaint at the earlier width probe, including links.
                    val metrics=TextPaint(paint).apply {
                        color=currentTextColor
                        linkColor=linkTextColors.getColorForState(this@ChatTextView.drawableState,linkTextColors.defaultColor)
                        bgColor=android.graphics.Color.TRANSPARENT
                    }
                    // Passing a previous view's layout to SpanUtils can yield
                    // width zero during recycling. Only use the probe canvas.
                    for(row in rows){
                        try {
                            row.draw(canvas,document,document.getSpanStart(row),document.getSpanEnd(row),0f,0,0,0,metrics)
                        }catch(e:IllegalArgumentException){
                            // A wide GFM table can have less room per cell than
                            // the plugin padding. Retain the readable source.
                            if(!e.message.orEmpty().startsWith("Layout:"))throw e
                            fits=false
                            break
                        }
                    }
                }
            }
            install(fits)
        }
        super.onMeasure(widthSpec,heightSpec)
    }

    private fun decorate(color:Int){
        backgroundInk.color=color
        val spans=text as? Spanned ?: return
        inline=spans.getSpans(0,spans.length,CodeSpan::class.java)
        tables=spans.getSpans(0,spans.length,TableSpan::class.java)
    }
    var reveal:InkReveal?=null
    private val mask=Paint(Paint.ANTI_ALIAS_FLAG).apply {blendMode=BlendMode.DST_OUT}
    private val selectionPath=Path()
    private val clip=android.graphics.Rect()

    override fun onLayout(changed:Boolean,left:Int,top:Int,right:Int,bottom:Int){
        super.onLayout(changed,left,top,right,bottom)
        reveal?.measure(layout)
    }

    override fun onDraw(canvas:Canvas){
        val motion=reveal
        val lines=layout
        if(motion==null || lines==null || motion.finished){
            drawMarkdown(canvas)
            return
        }
        val end=motion.end.coerceAtMost(lines.text.length)
        if(end==0)return
        val start=motion.fading.firstOrNull()?.start?.coerceAtMost(end) ?: end
        val last=lines.getLineForOffset(end-1)
        val top=totalPaddingTop+lines.getLineTop(lines.getLineForOffset(start.coerceAtMost(end-1)))
        val bottom=totalPaddingTop+lines.getLineBottom(last)
        // Only the newly revealed strip needs an offscreen layer. Settled
        // paragraphs keep the same text, span geometry and line breaks.
        if(top>0){
            val saved=canvas.save()
            if(canvas.clipRect(0,0,width,top))drawMarkdown(canvas)
            canvas.restoreToCount(saved)
        }
        if(!canvas.getClipBounds(clip) || clip.bottom<=top || clip.top>=bottom)return
        val saved=canvas.saveLayer(0f,top.toFloat(),width.toFloat(),bottom.toFloat(),null)
        canvas.clipRect(0,top,width,bottom)
        drawMarkdown(canvas)
        canvas.translate(totalPaddingLeft.toFloat(),totalPaddingTop.toFloat())
        fun dim(from:Int,to:Int,opacity:Float){
            if(to<=from)return
            selectionPath.rewind()
            lines.getSelectionPath(from,to,selectionPath)
            mask.alpha=(255f*(1f-opacity)).roundToInt()
            canvas.drawPath(selectionPath,mask)
        }
        for(run in motion.fading){
            val t=((motion.now-run.started)/180f).coerceIn(0f,1f)
            dim(run.start,run.end.coerceAtMost(end),t*t*(3f-2f*t))
        }
        dim(end,lines.getLineEnd(last),0f)
        canvas.restoreToCount(saved)
    }
    private fun drawMarkdown(canvas:Canvas){
        val lines=layout
        val spans=lines?.text as? Spanned
        if(lines==null || spans==null || (inline.isEmpty() && tables.isEmpty())){
            super.onDraw(canvas)
            return
        }
        val save=canvas.save()
        val dx=totalPaddingLeft.toFloat()
        val dy=totalPaddingTop.toFloat()
        if(!canvas.getClipBounds(clip)){
            canvas.restoreToCount(save)
            return
        }
        val topLine=lines.getLineForVertical(clip.top-totalPaddingTop)
        val bottomLine=lines.getLineForVertical(clip.bottom-totalPaddingTop)
        val from=lines.getLineStart(topLine)
        val until=lines.getLineEnd(bottomLine)
        // Query only the spans crossing this strip. A reveal repaints the
        // tail several times even when thousands of earlier spans are stable.
        val codes=if(inline.size>24 && until-from<spans.length/2)
            spans.getSpans(from,until,CodeSpan::class.java) else inline
        for(code in codes){
            val start=spans.getSpanStart(code)
            val end=spans.getSpanEnd(code)
            if(start<0 || end<=start || start>=until || end<=from)continue
            val last=lines.getLineForOffset(end-1)
            for(row in maxOf(topLine,lines.getLineForOffset(start))..minOf(bottomLine,last)){
                val l=if(start<=lines.getLineStart(row))lines.getLineLeft(row) else lines.getPrimaryHorizontal(start)
                val r=if(end>=lines.getLineVisibleEnd(row))lines.getLineRight(row) else lines.getPrimaryHorizontal(end)
                val center=dy+lines.getLineBaseline(row)-textSize*.34f
                val half=textSize*.74f
                canvas.drawRoundRect(dx+minOf(l,r),center-half,dx+maxOf(l,r),center+half,6*unit,6*unit,backgroundInk)
            }
        }
        for(table in tables){
            val start=spans.getSpanStart(table)
            val end=spans.getSpanEnd(table)
            if(start<0 || end<=start || start>=until || end<=from)continue
            val top=dy+lines.getLineTop(lines.getLineForOffset(start))
            val bottom=dy+lines.getLineBottom(lines.getLineForOffset(end-1))
            shape.rewind()
            shape.fillType=Path.FillType.EVEN_ODD
            shape.addRect(dx,top,dx+lines.width,bottom,Path.Direction.CW)
            shape.addRoundRect(dx,top,dx+lines.width,bottom,13*unit,13*unit,Path.Direction.CW)
            canvas.clipOutPath(shape)
        }
        super.onDraw(canvas)
        canvas.restoreToCount(save)
    }
}

// Draw only the visible line slice. A multi-line block keeps its outside corners
// when the TextView is partially clipped or a streaming reply grows.
private class ChatCodeBlock(theme:MarkwonTheme,fill:Int,private val radius:Float):CodeBlockSpan(theme){
    private val background=Paint(Paint.ANTI_ALIAS_FLAG).apply {color=fill}
    override fun drawLeadingMargin(canvas:Canvas,paint:Paint,x:Int,dir:Int,top:Int,baseline:Int,bottom:Int,
        text:CharSequence,start:Int,end:Int,first:Boolean,layout:Layout){
        val spans=text as? Spanned ?: return
        val left=if(dir==1)x.toFloat() else 0f
        val right=if(dir==1)layout.width.toFloat() else x.toFloat()
        val y1=if(start<=spans.getSpanStart(this))top.toFloat() else top-radius
        val y2=if(end>=spans.getSpanEnd(this))bottom.toFloat() else bottom+radius
        val save=canvas.save()
        canvas.clipRect(left,top.toFloat(),right,bottom.toFloat())
        canvas.drawRoundRect(left,y1,right,y2,radius,radius,background)
        canvas.restoreToCount(save)
    }
}

private fun paragraphSpacing(text:Spanned,gap:Int):Spanned {
    if(!text.contains("\n\n"))return text
    val result=SpannableStringBuilder(text)
    for(i in 1 until text.length){
        if(text[i]=='\n' && text[i-1]=='\n' && text.getSpans(i,i+1,CodeBlockSpan::class.java).isEmpty()){
            result.setSpan(LineHeightSpan.Standard(gap),i,i+1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    return result
}

private class MarkdownPalette(colors:androidx.compose.material3.ColorScheme){
    private val surface=colors.surface
    private val dark=surface.luminance()<.5f
    private val accent=colors.primary
    private fun wash(color:Color,alpha:Float)=color.copy(alpha=alpha).compositeOver(surface)
    val text=colors.onSurface.toArgb()
    val inlineFill=wash(accent,if(dark).14f else .09f)
    val inlineInk=readable(lerp(accent,colors.onSurface,if(dark).18f else .08f),inlineFill).toArgb()
    val header=wash(accent,if(dark).15f else .10f)
    val link=readable(readable(accent,header),surface).toArgb()
    val rule=colors.onSurface.copy(alpha=if(dark).20f else .15f).toArgb()
    val odd=wash(colors.onSurface,if(dark).065f else .035f).toArgb()
    val even=wash(colors.onSurface,if(dark).033f else .012f).toArgb()
    val block=lerp(surface,colors.surfaceContainerHigh,if(dark).73f else .83f)
    val code=readable(lerp(colors.onSurface,accent,.12f),block).toArgb()
    val quote=accent.copy(alpha=if(dark).73f else .60f).toArgb()
    val selection=accent.copy(alpha=if(dark).31f else .23f).toArgb()
}

@Composable private fun markdownPalette():MarkdownPalette {
    val scheme=MaterialTheme.colorScheme
    return remember(scheme){MarkdownPalette(scheme)}
}

@Composable internal fun rememberChatMarkdown():Markwon {
    val context=LocalContext.current
    val colors=MaterialTheme.colorScheme
    val palette=markdownPalette()
    val locate by rememberUpdatedState(LocalTimeline.current?.locate)
    val density=LocalDensity.current
    return remember(context,colors,density){
        fun dp(value:Int)=with(density){value.dp.roundToPx()}
        val code=with(density){12.5.sp.roundToPx()}
        val divider=palette.rule
        val table=TableTheme.buildWithDefaults(context).tableCellPadding(dp(9))
            .tableBorderWidth(maxOf(1,dp(1)/2)).tableBorderColor(divider)
            .tableHeaderRowBackgroundColor(palette.header.toArgb())
            .tableOddRowBackgroundColor(palette.odd)
            .tableEvenRowBackgroundColor(palette.even).build()
        Markwon.builder(context)
            .usePlugin(HtmlPlugin.create())
            .usePlugin(TablePlugin.create(table))
            .usePlugin(TaskListPlugin.create(colors.primary.toArgb(),colors.outline.toArgb(),colors.onPrimary.toArgb()))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(LinkifyPlugin.create(android.text.util.Linkify.WEB_URLS or android.text.util.Linkify.EMAIL_ADDRESSES))
            .usePlugin(ImagesPlugin.create {it.addSchemeHandler(NetworkSchemeHandler.create())})
            .usePlugin(MovementMethodPlugin.create(TableAwareMovementMethod.create()))
            .usePlugin(object:AbstractMarkwonPlugin(){
                override fun configureTheme(builder:MarkwonTheme.Builder){
                    builder.linkColor(palette.link).isLinkUnderlined(false)
                        .headingTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL))
                        .headingTextSizeMultipliers(floatArrayOf(1.43f,1.29f,1.15f,1.07f,1f,1f))
                        .headingBreakHeight(0).headingBreakColor(android.graphics.Color.TRANSPARENT)
                        .thematicBreakColor(divider).thematicBreakHeight(maxOf(1,dp(1)/2))
                        .blockMargin(dp(18)).blockQuoteWidth(dp(3)).blockQuoteColor(palette.quote)
                        .listItemColor(colors.primary.toArgb()).bulletWidth(dp(5))
                        .codeBackgroundColor(palette.inlineFill.toArgb()).codeTextColor(palette.inlineInk)
                        .codeTextSize(code).codeTypeface(Typeface.MONOSPACE)
                        .codeBlockBackgroundColor(palette.block.toArgb()).codeBlockTextColor(palette.code)
                        .codeBlockMargin(dp(14)).codeBlockTextSize(code).codeBlockTypeface(Typeface.MONOSPACE)
                }
                override fun configureSpansFactory(builder:MarkwonSpansFactory.Builder){
                    val factory=SpanFactory {config,_->
                        ChatCodeBlock(config.theme(),palette.block.toArgb(),dp(16).toFloat())
                    }
                    builder.setFactory(Code::class.java){config,_->
                        object:CodeSpan(config.theme()){
                            override fun updateDrawState(paint:TextPaint){
                                super.updateDrawState(paint)
                                paint.bgColor=android.graphics.Color.TRANSPARENT
                            }
                        }
                    }
                    builder.setFactory(BlockQuote::class.java){config,_->
                        object:BlockQuoteSpan(config.theme()){
                            private val bar=Paint(Paint.ANTI_ALIAS_FLAG).apply {color=palette.quote}
                            override fun drawLeadingMargin(canvas:Canvas,paint:Paint,x:Int,dir:Int,top:Int,baseline:Int,bottom:Int,
                                text:CharSequence,start:Int,end:Int,first:Boolean,layout:Layout){
                                val spans=text as? Spanned ?: return
                                val width=dp(3).toFloat()
                                val left=x+dir*dp(3).toFloat()
                                val y1=if(start<=spans.getSpanStart(this))top.toFloat() else top-width
                                val y2=if(end>=spans.getSpanEnd(this))bottom.toFloat() else bottom+width
                                val save=canvas.save()
                                canvas.clipRect(left,top.toFloat(),left+width,bottom.toFloat())
                                canvas.drawRoundRect(left,y1,left+width,y2,width/2,width/2,bar)
                                canvas.restoreToCount(save)
                            }
                        }
                    }
                    builder.setFactory(FencedCodeBlock::class.java,factory)
                    builder.setFactory(IndentedCodeBlock::class.java,factory)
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
                                    android.widget.Toast.makeText(view.context,uiString(R.string.chat_no_link_app),android.widget.Toast.LENGTH_SHORT).show()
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
    if(!content.contains('.'))return content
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

private class InkReveal(initial:Int=0) {
    class Run(val start:Int,val end:Int,val started:Long)
    val fading=ArrayDeque<Run>()
    var end=initial
    var now=0L
    var finished=initial>0
    var height by mutableIntStateOf(0)
    var view:ChatTextView?=null

    fun measure(layout:Layout?){
        if(layout==null)return
        val at=end.coerceAtMost(layout.text.length)
        // A previous network batch may already have finished fading. Do not
        // expose the new document in full between setText and its first tick.
        if(at<layout.text.length)finished=false
        height=if(finished)layout.height else if(at==0)0 else layout.getLineBottom(layout.getLineForOffset(at-1))
    }

    fun tick(at:Int,length:Int){
        now=SystemClock.uptimeMillis()
        if(at<end)fading.clear()
        if(at>end)fading.addLast(Run(end,at,now))
        while(fading.isNotEmpty() && now-fading.first().started>=180L)fading.removeFirst()
        end=at
        finished=end>=length && fading.isEmpty()
        measure(view?.layout)
        view?.invalidate()
    }
}

// One small cache per list and themed renderer. The offset distinguishes
// duplicate messages whose table spans have mutable per-view layouts.
internal class ReplyDocuments {
    private data class Entry(val source:String,val spans:Spanned)
    private val entries=object:android.util.LruCache<Int,Entry>(160*1024){
        override fun sizeOf(key:Int,value:Entry)=512+value.source.length+value.spans.length
    }
    fun read(offset:Int,body:String)=entries.get(offset)?.takeIf {it.source==body}?.spans
    fun save(offset:Int,body:String,spans:Spanned){
        if(body.length>48*1024 || body.contains("![") || body.contains("<img",ignoreCase=true))return
        if(spans.getSpans(0,spans.length,io.noties.markwon.image.AsyncDrawableSpan::class.java).isEmpty())
            entries.put(offset,Entry(body,spans))
    }
}
@Composable internal fun AssistantReply(body:String,renderer:Markwon,marker:ReplyReveal?=null,compact:Boolean=false,
    streaming:Boolean=false,resume:Boolean=false,rail:RailMotion?=null,documents:ReplyDocuments?=null,offset:Int=0){
    val context=LocalContext.current
    val touch=LocalTouch.current
    val animate=remember(marker){
        val access=context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        marker!=null && (if(resume)streaming else !marker.claimed && (marker.live || SystemClock.uptimeMillis()-marker.created<1400)) &&
            ValueAnimator.areAnimatorsEnabled() && !access.isTouchExplorationEnabled
    }
    val locate by rememberUpdatedState(LocalTimeline.current?.locate)
    val latestBody by rememberUpdatedState(body)
    val gap=with(LocalDensity.current){8.sp.roundToPx()}
    val receiving by rememberUpdatedState(streaming)
    // Make a short unformatted prompt measurable on the send frame. This
    // also avoids queueing parser work for every prompt crossed by a seek.
    val direct=remember(body,compact,streaming){
        if(compact && !streaming && body.length<=1024 && body.isNotEmpty() &&
            !body.contains("\n\n") && !body.contains("  ") &&
            body.none {it.code==96 || it in "*_<>[]!|&~#\\.:@+-=\r\t"})
            android.text.SpannedString(body) else null
    }
    val initial=remember(documents,offset,renderer){if(streaming)null else documents?.read(offset,body)}
    val seeking=remember(rail){rail?.dragging==true}
    // Changing theme should recolor the existing view immediately, then
    // replace its themed spans in place without collapsing the list row.
    val document=remember(offset){mutableStateOf(initial)}
    if(direct==null)LaunchedEffect(renderer,gap,offset,documents){
        // Skip rows crossed in a few frames. Let a stationary finger see the
        // real document without requiring a release or another scroll.
        if(seeking && marker==null && initial==null && rail!=null){
            kotlinx.coroutines.withTimeoutOrNull(95){
                snapshotFlow {rail.dragging}.first {!it}
            }
        }
        var previous:String?=null
        snapshotFlow {latestBody to receiving}.conflate().collect {(source,live)->
            val hit=if(live)null else documents?.read(offset,source)
            if(hit!=null)document.value=hit
            else if(previous!=source){
                val rendered=withContext(Dispatchers.Default){
                    val job=currentCoroutineContext()
                    synchronized(renderer){
                        job.ensureActive()
                        val parsed=renderer.toMarkdown(source)
                        job.ensureActive()
                        linkProjectReferences(paragraphSpacing(parsed,gap)){locate?.invoke(it)}
                    }
                }
                document.value=rendered
            }
            previous=source
            if(!live && hit==null)document.value?.let {documents?.save(offset,source,it)}
            // Conflate updates on very long streams, never queue whole parses.
            if(live && source.length>8000)delay(if(source.length>32000)160 else 80)
        }
    }
    // Zero-height placeholders cause LazyColumn to clamp its saved offset while
    // Markdown is parsed off-thread. Keep only the last measured footprint per
    // message, never the TextView, links, drawables or a second copy of the text.
    val density=LocalDensity.current
    val footprints=if(compact || streaming || documents==null)null else LocalTimeline.current?.data?.footprints
    val footprint=rememberSaveable {IntArray(2)}
    // A seek replaces the viewport before asynchronous Markdown is ready.
    // Use the same TextView for plain text, avoiding raw markup or image data.
    val styled=direct ?: document.value ?: if(seeking && marker==null && !streaming)remember(body){
        if(body.length<=1024 && body.none {it.code==96 || it in "*_<>[]!|&~#\\\n"})
            android.text.SpannedString(body) else null
    } else null
    if(styled==null){
        if(seeking && marker==null && !streaming){
            val ink=MaterialTheme.colorScheme.onSurface.copy(alpha=.10f)
            val n=remember(body){(1+body.take(600).count {it=='\n'}+body.length/48).coerceIn(1,12)}
            val h=with(LocalDensity.current){if(footprint[1]>0)footprint[1].toDp() else (22*n).sp.toDp()}
            val w=with(LocalDensity.current){if(footprint[0]>0)footprint[0].toDp() else if(compact)142.dp else 320.dp}
            androidx.compose.foundation.Canvas(Modifier.size(w,h)){
                val line=22.sp.toPx()
                val ends=androidx.compose.ui.geometry.CornerRadius(4.dp.toPx())
                for(i in 0 until n){
                    if((i+.7f)*line>size.height)break
                    drawRoundRect(ink,androidx.compose.ui.geometry.Offset(0f,(i+.3f)*line),
                        androidx.compose.ui.geometry.Size(size.width*(if(i==n-1).58f else .92f),line*.4f),ends)
                }
            }
        }else if(footprint[1]>0)with(density){
            Spacer(Modifier.size(footprint[0].toDp(),footprint[1].toDp()))
        }else if(footprints!=null){
            // Reserve the actual previous footprint during async parsing. A
            // zero-height reply would mount many more LazyColumn rows first.
            Spacer(Modifier.fillMaxWidth().layout {measurable,constraints->
                val h=footprints.height(offset,body,constraints.maxWidth,density.density,density.fontScale)
                    .coerceIn(constraints.minHeight,constraints.maxHeight)
                val child=measurable.measure(constraints.copy(minHeight=h,maxHeight=h))
                layout(child.width,h){child.place(0,0)}
            })
        }
        return
    }
    // On return, begin at the end of the buffered response. Only new text types in.
    val motion=remember(marker,animate){if(animate)InkReveal(if(resume)styled.length else 0) else null}
    LaunchedEffect(styled,marker){
        if(motion==null)return@LaunchedEffect
        marker?.claimed=true
        val first=motion.end.coerceAtMost(styled.length)
        val count=styled.length-first
        if(count==0 && motion.finished){motion.tick(first,styled.length);return@LaunchedEffect}
        // Only segment the new suffix and its adjoining paragraph. Preserve
        // grapheme context across network boundaries without copying the prefix.
        val base=if(first==0)0 else android.text.TextUtils.lastIndexOf(styled,'\n',first-1)+1
        val breaks=BreakIterator.getCharacterInstance().apply {
            setText(android.text.TextUtils.substring(styled,base,styled.length))
        }
        val duration=(count*19L).coerceIn(65L,1800L)
        val started=SystemClock.uptimeMillis()
        var lastTouch=0L
        motion.tick(first,styled.length)
        while(!motion.finished){
            withFrameNanos {}
            val now=SystemClock.uptimeMillis()
            val at=first+((now-started).coerceAtMost(duration)*count/duration).toInt()
            val edge=if(at>=styled.length)styled.length else if(at<=motion.end)motion.end else base+breaks.following(at-base-1)
            if(edge>motion.end && now-lastTouch>=32L){
                touch?.play(TouchCue.Type)
                lastTouch=now
            }
            motion.tick(edge,styled.length)
        }
    }
    // Never replace the TextView's text on a reveal frame. Only expose a new
    // measured line when its first grapheme arrives.
    // A table delimiter or a closing fence can reinterpret several already
    // visible lines. Keep their space until the final layout has settled.
    var reserved by remember(motion){mutableIntStateOf(0)}
    if(motion!=null)LaunchedEffect(motion){
        snapshotFlow {motion.height to receiving}.collectLatest {(height,receiving)->
            if(height>=reserved)reserved=height
            else if(!receiving){
                delay(120)
                androidx.compose.animation.core.animate(reserved.toFloat(),height.toFloat(),
                    animationSpec=androidx.compose.animation.core.tween(190)){v,_->reserved=v.roundToInt()}
            }
        }
    }
    val frame=if(motion==null)Modifier else Modifier.clipToBounds().layout {measurable,constraints->
        val child=measurable.measure(constraints)
        val shown=maxOf(motion.height,reserved).coerceIn(constraints.minHeight,constraints.maxHeight)
        layout(child.width,shown){child.place(0,0)}
    }
    val style=chatBody()
    val px=with(density){style.fontSize.toPx()}
    val palette=markdownPalette()
    val ink=palette.text
    val link=palette.link
    val selection=palette.selection
    val height=with(density){style.lineHeight.toPx()}
    val inlineColor=palette.inlineFill.toArgb()
    AndroidView(factory={ctx->ChatTextView(ctx).apply {
        includeFontPadding=false
        setTextIsSelectable(true)
        breakStrategy=android.text.Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency=android.text.Layout.HYPHENATION_FREQUENCY_NONE
    }},modifier=(if(compact)Modifier else Modifier.fillMaxWidth()).onSizeChanged {size->
        if(size.height>0){
            footprint[0]=size.width
            footprint[1]=size.height
            footprints?.remember(offset,body,size.width,density.density,density.fontScale,size.height)
        }
    }.then(frame),onReset=ChatTextView::resetDocument,onRelease=ChatTextView::resetDocument,update={view->
        view.reveal=motion
        motion?.view=view
        if(view.linkTextColors.defaultColor!=link)view.setLinkTextColor(link)
        if(view.highlightColor!=selection)view.highlightColor=selection
        if(view.currentTextColor!=ink)view.setTextColor(ink)
        if(view.textSize!=px)view.setTextSize(TypedValue.COMPLEX_UNIT_PX,px)
        val extra=(height-view.paint.fontSpacing).coerceAtLeast(0f)
        if(view.lineSpacingExtra!=extra)view.setLineSpacing(extra,1f)
        view.submit(renderer,styled,inlineColor,body)
    })
}
