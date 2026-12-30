package com.alky.aide

import androidx.compose.animation.core.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.*

internal class RailColors(val track:Color,val lanes:List<Color>)

@Composable internal fun rememberRailColors():RailColors {
    val theme=MiuixTheme.colorScheme
    val light=theme.surface.luminance()>.5f
    return remember(light,theme.onSurfaceVariantSummary){
        RailColors(theme.onSurfaceVariantSummary,if(light)
            listOf(Color(0xff2876dc),Color(0xff149a85),Color(0xff9b65dd),Color(0xffe78a32),Color(0xff8994a4))
        else listOf(Color(0xff75b3ff),Color(0xff54ddc2),Color(0xffc59dff),Color(0xffffb864),Color(0xffa2adbb)))
    }
}

private val kinds=listOf("输入","缓存命中","输出","推理","未分类")
private fun TokenParts.values()=longArrayOf(input,cached,output,reasoning,other)
// Only run from the UI thread. Reuse the grouping formatter while scrubbing.
private val groupedCount=ThreadLocal.withInitial {NumberFormat.getIntegerInstance(Locale.US)}
private fun Long.formatted()=groupedCount.get()!!.format(this)

@Composable private fun RailGlass(
    scene:GraphicsLayer?,origin:()->Offset,radius:Dp,modifier:Modifier=Modifier,
    content:@Composable BoxScope.()->Unit
){
    val colors=MiuixTheme.colorScheme
    val display=LocalDisplay.current
    val glass=display.style==VisualStyle.GLASS
    val base=if(glass)androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer else colors.surface
    val light=base.luminance()>.5f
    val density=LocalDensity.current.density
    val shape=RoundedCornerShape(radius)
    val strength=display.glassLevel
    val optics=remember(light,density,radius,strength){
        BackdropOptics(light,strength,density/4f,false,radius.value,blurDp=18f)
    }
    val edge=remember(light,colors.onSurfaceVariantSummary){
        Brush.linearGradient(listOf(Color.White.copy(alpha=if(light).94f else .20f),
            colors.onSurfaceVariantSummary.copy(alpha=.16f),Color.White.copy(alpha=if(light).64f else .06f)))
    }
    Box(modifier.shadow(if(glass)5.dp else 2.dp,shape).clip(shape).border(1.dp,edge,shape)){
        // Reuse the unfiltered list recording. The panel and rail are never
        // recorded into their own backdrop, even during a seek or a resize.
        Spacer(Modifier.matchParentSize().background(base))
        if(glass && scene!=null)Box(Modifier.matchParentSize()){
            DockBackdrop(scene,optics,origin,reduction=4)
        }
        val tint=colors.primary
        val coat=remember(glass,scene,base,tint,strength){
            val alpha=if(glass && scene!=null).68f-.04f*strength else .99f
            Brush.linearGradient(listOf(lerp(base,tint,.10f).copy(alpha=alpha),base.copy(alpha=alpha),
                lerp(base,tint,.036f).copy(alpha=alpha)))
        }
        Spacer(Modifier.matchParentSize().background(coat))
        content()
    }
}

@Composable internal fun RailPreview(turn:Int,title:String,scene:GraphicsLayer?,origin:()->Offset) {
    RailGlass(scene,origin,18.dp){
        Row(Modifier.padding(horizontal=13.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
            Text("${turn+1}",style=chatLabel(),fontWeight=FontWeight.Bold,color=MiuixTheme.colorScheme.primary)
            Spacer(Modifier.width(9.dp))
            Text(title,style=chatBody(),color=MiuixTheme.colorScheme.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
}

// One rounded silhouette per stack. Interior boundaries stay straight so a
// narrow slice (for instance reasoning) never vanishes between two rounded caps.
private fun DrawScope.stack(values:LongArray,colors:RailColors,x:Float,y:Float,width:Float,height:Float,alpha:Float=1f) {
    val total=values.sum()
    if(total<=0 || width<=0 || height<=0)return
    var left=x
    val r=min(width,height)/2f
    val radius=CornerRadius(r)
    for(i in values.indices){
        if(values[i]<=0)continue
        val w=width*values[i]/total
        if(left>=x+r && left+w<=x+width-r){
            drawRect(colors.lanes[i],Offset(left,y),Size(w,height),alpha=alpha)
        }else{
            clipRect(left=left,right=left+w){
                drawRoundRect(colors.lanes[i],Offset(x,y),Size(width,height),radius,alpha=alpha)
            }
        }
        left+=w
    }
}

internal fun heatBins(turns:List<TurnUsage?>,bands:List<RailBand>):List<TokenParts> =
    bands.map {band->
        var total=TokenParts()
        for(i in band.first until band.limit)turns.getOrNull(i)?.let {total+=it.parts}
        total
    }

// A single coordinate system for the grip, viewport, markers and bar caps.
// No panel or background layer is needed behind the chart.
@Composable internal fun RailChart(modifier:Modifier,index:RailIndex,list:LazyListState,bounds:RailBounds,
    colors:RailColors,report:RailReport?,open:State<Float>,pressed:State<Float>,finger:State<Float?>,inset:Dp,selection:State<Int?>){
    val primary=MiuixTheme.colorScheme.primary
    val surface=androidx.compose.material3.MaterialTheme.colorScheme.surface
    val ready=animateFloatAsState(if(report!=null)1f else 0f,tween(210),label="用量分布")
    val show by remember(pressed,open){derivedStateOf {pressed.value>.001f || open.value>.001f}}
    Spacer(modifier.graphicsLayer().drawWithCache {
        val pad=min(inset.toPx(),size.height*.3f)
        val shift=bounds.reserve.toPx().coerceAtMost(size.height*.70f)
        val height=(size.height-2*pad-shift).coerceAtLeast(1f)
        val bands=if(show)index.bands(5.dp.toPx()/height) else emptyList()
        val totals=if(report==null)emptyList() else heatBins(report.turns,bands)
        val peak=totals.maxOfOrNull {it.total}?.coerceAtLeast(1L) ?: 1L
        val stacks=totals.map {it.values()}
        val center=size.width-6.dp.toPx()
        val right=center-7.dp.toPx()
        val lengths=FloatArray(bands.size){i->
            val amount=totals.getOrNull(i)?.total ?: 0L
            if(amount<=0L)0f else (amount.toFloat()/peak*(right-7.dp.toPx())).coerceAtLeast(2.dp.toPx())
        }
        val lines=FloatArray(bands.size){i->
            val prev=if(i==0)1f else bands[i].at-bands[i-1].at
            val next=if(i==bands.lastIndex)1f else bands[i+1].at-bands[i].at
            minOf(6.dp.toPx(),min(prev,next)*height*.61f)
        }
        val rim=Stroke(1.15.dp.toPx())
        onDrawBehind {
            val t=open.value.coerceIn(0f,1f)
            val dots=pressed.value.coerceIn(0f,1f)
            val selected=selection.value
            val position=finger.value ?: index.progress(list)
            val top=pad+t*shift
            val track=(size.height-pad-top).coerceAtLeast(1f)
            val y=top+position*track
            val color=lerp(colors.track,primary,dots)
            if(t<1f){
                drawLine(color.copy(alpha=(.13f+.13f*dots)*(1f-t)),Offset(center,top),
                    Offset(center,top+track),1.dp.toPx(),StrokeCap.Round)
            }
            val half=1.6.dp.toPx()+dots*2.3.dp.toPx()
            val start=center-half
            val grip=min(11.dp.toPx(),pad)*(1f-dots)+half
            var left=start
            var upper=y-grip
            var lower=y+grip
            if(t>0f){
                val visible=index.visible(list)
                val a=top+visible.start*track
                val b=top+visible.endInclusive*track
                val minimum=minOf(18.dp.toPx(),size.height)
                val h=max(b-a,minimum)
                val u=((a+b-h)*.5f).coerceIn(0f,(size.height-h).coerceAtLeast(0f))
                left=start*(1f-t)
                upper+=(u-upper)*t
                lower+=(u+h-lower)*t
            }
            val edge=center+half+(size.width-center-half)*t
            val outer=Size((edge-left).coerceAtLeast(1f),(lower-upper).coerceAtLeast(1f))
            val radius=CornerRadius(min(min(outer.width,outer.height)*.5f,10.dp.toPx()))
            val corner=Offset(left,upper)
            val opacity=t*t*(3f-2f*t)
            if(t>0f)drawRoundRect(primary.copy(alpha=.12f*opacity),corner,outer,radius)
            if(dots>0f || t>0f){
                for(i in bands.indices){
                    val cy=top+bands[i].at*track
                    val inside=cy in upper..lower
                    val reveal=(t*1.12f-.12f*bands[i].at).coerceIn(0f,1f)*ready.value
                    if(reveal>0f){
                        val w=lengths[i]*reveal
                        val h=lines[i]
                        if(w>0f)stack(stacks[i],colors,right-w,cy-h/2,w,h,(if(inside)1f else .78f)*reveal)
                        else drawRoundRect(colors.track.copy(alpha=.38f*reveal),Offset(right-6.dp.toPx(),cy-1.dp.toPx()),
                            Size(6.dp.toPx(),2.dp.toPx()),CornerRadius(1.dp.toPx()))
                    }
                    if(selected!=null && selected>=bands[i].first && selected<bands[i].limit)
                        drawCircle(primary,4.4.dp.toPx(),Offset(center,cy),alpha=opacity,style=rim)
                    val strength=max(dots,t)
                    drawCircle(primary.copy(alpha=(if(inside).95f else .52f)*strength),
                        (2.05f+if(inside).4f else 0f).dp.toPx()*strength,Offset(center,cy))
                }
            }
            if(t<1f){
                drawRoundRect(surface.copy(alpha=.8f*(1f-t)),corner,outer,radius,style=Stroke(2.dp.toPx()))
                drawRoundRect(color.copy(alpha=(.56f+.44f*dots)*(1f-opacity)),corner,outer,radius)
            }
            if(t>0f)drawRoundRect(primary.copy(alpha=.65f*opacity),corner,outer,radius,style=rim)
        }
    })
}

@Composable private fun Gauge(usage:ContextUsage?) {
    val fraction=usage?.fraction
    val scheme=MiuixTheme.colorScheme
    val ink=if((fraction ?: 0f)>.9f)scheme.error else scheme.primary
    val amount=remember {Animatable(0f)}
    LaunchedEffect(fraction){amount.animateTo(fraction ?: 0f,tween(430))}
    val track=scheme.onSurfaceVariantSummary.copy(alpha=.13f)
    val stroke=remember(ink){Brush.sweepGradient(listOf(ink,lerp(ink,Color(0xff55cebf),.65f),ink))}
    Box(Modifier.size(37.dp),contentAlignment=Alignment.Center){
        Canvas(Modifier.fillMaxSize().padding(3.dp)){
            val pen=Stroke(3.dp.toPx(),cap=StrokeCap.Round)
            drawArc(track,130f,280f,false,style=pen)
            if(amount.value>0f)drawArc(stroke,130f,280f*amount.value,false,style=pen)
        }
        Text(if(fraction==null)"—" else "${(fraction*100).roundToInt()}%",style=chatLabel().copy(fontSize=10.sp),
            color=scheme.onSurface,fontWeight=FontWeight.SemiBold,maxLines=1)
    }
}

private fun Long.shortCount():String {
    if(this<10000L)return formatted()
    val unit=if(this>=1000000L)1000000L else 1000L
    val precision=if(unit>1000L && this<10*unit)100 else 10
    val rounded=(toDouble()/unit*precision).roundToLong().toDouble()/precision
    return rounded.toString().removeSuffix(".0")+(if(unit==1000L)"k" else "M")
}

@Composable private fun Metric(caption:String,value:String,modifier:Modifier,compact:Boolean,highlight:Boolean=false){
    val scheme=MiuixTheme.colorScheme
    Column(modifier,verticalArrangement=Arrangement.Center){
        Row(verticalAlignment=Alignment.CenterVertically){
            if(highlight){
                val ink=scheme.primary
                Canvas(Modifier.size(10.dp)){
                    val pen=1.4.dp.toPx()
                    drawLine(ink,Offset(size.width*.55f,size.height*.18f),Offset(size.width*.24f,center.y),pen,StrokeCap.Round)
                    drawLine(ink,Offset(size.width*.24f,center.y),Offset(size.width*.55f,size.height*.82f),pen,StrokeCap.Round)
                }
            }
            Text(caption,style=chatLabel().copy(fontSize=if(compact)10.sp else 11.sp,lineHeight=14.sp),
                color=if(highlight)scheme.primary else lerp(scheme.onSurfaceVariantSummary,scheme.onSurface,.24f),
                maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis)
        }
        Text(value,style=chatBody().copy(fontSize=if(compact)12.sp else 13.sp,lineHeight=18.sp,
            fontFeatureSettings="tnum"),color=scheme.onSurface,fontWeight=FontWeight.SemiBold,
            maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis)
    }
}

@Composable internal fun UsagePanel(report:RailReport?,turn:Int?,live:ContextUsage?,colors:RailColors,
    scene:GraphicsLayer?,origin:()->Offset,bounds:RailBounds,onOverview:()->Unit,close:()->Unit){
    val scheme=MiuixTheme.colorScheme
    val data=turn?.let {report?.turns?.getOrNull(it)}
    val window=if(turn==null)report?.latest ?: live else data?.last
    val coverage=if(turn==null)report?.coverage else data?.coverage
    val rate=coverage?.rate
    val partial=rate!=null && (coverage.partial || (turn==null && report!=null && report.reported<report.turns.size))
    val percent=remember(rate){rate?.let {"%.1f%%".format(Locale.US,it*100)} ?: "—"}
    val short=bounds.short
    val compact=bounds.width<337.dp || LocalDensity.current.fontScale>1.12f
    val amount=window?.used
    val cap=window?.capacity
    val windowTitle=when {
        cap!=null || amount==null -> uiString(R.string.chat_window)
        turn==null -> uiString(R.string.chat_last_request)
        else -> uiString(R.string.chat_turn_request)
    }
    val mix=if(turn==null)report?.takeIf {it.reported>0}?.total else data?.parts
    val estimated=if(turn==null)report?.estimated==true else data?.estimated==true
    val figures=remember(mix){mix?.values()}
    val prefix=if(window?.estimated==true)uiString(R.string.chat_estimated) else ""
    val used=when {
        amount==null -> uiString(R.string.chat_no_usage)
        cap==null -> prefix+if(compact)amount.shortCount() else amount.formatted()
        compact || amount>=100000L || cap>=1000000L -> prefix+amount.shortCount()+" / "+cap.shortCount()
        else -> prefix+amount.formatted()+" / "+cap.formatted()
    }
    val total=if(mix==null)"—" else (if(estimated)uiString(R.string.chat_estimated) else "")+
        (if(compact || mix.total>=100000L)mix.total.shortCount() else mix.total.formatted())
    val scope=if(turn==null)uiString(R.string.chat_total) else uiString(R.string.chat_turn, turn+1)
    val detail=buildString {
        if(window!=null){
            append(if(turn==null)uiString(R.string.chat_request_prefix) else uiString(R.string.chat_last_prefix))
            append(window.label)
            if(cap!=null)append(uiString(R.string.chat_remaining, (cap-window.used).coerceAtLeast(0)))
        }
        if(turn==null && report!=null)append(uiString(R.string.chat_recorded_turns, report.reported, report.turns.size))
    }
    val focus=remember {Animatable(1f)}
    LaunchedEffect(turn){
        focus.snapTo(.72f)
        focus.animateTo(1f,tween(165))
    }
    RailGlass(scene,origin,if(short)18.dp else 21.dp,Modifier.fillMaxSize().pointerInput(Unit){
        awaitPointerEventScope {while(true)awaitPointerEvent()}
    }){
        Column(Modifier.fillMaxSize().padding(horizontal=if(compact)10.dp else 14.dp,
            vertical=if(short)4.dp else 8.dp),verticalArrangement=Arrangement.SpaceEvenly){
            Row(Modifier.fillMaxWidth().weight(1.15f).graphicsLayer {
                alpha=focus.value
                translationY=5.dp.toPx()*(1f-focus.value)
            },verticalAlignment=Alignment.CenterVertically){
                if(bounds.width>=292.dp && cap!=null) {
                    Gauge(window)
                    Spacer(Modifier.width(8.dp))
                }
                Metric(windowTitle,used,Modifier.weight(if(compact)1.55f else 1.85f)
                    .semantics {heading();stateDescription=detail},compact)
                val back=if(turn==null)Modifier else Modifier.clip(RoundedCornerShape(9.dp))
                    .clickable(onClickLabel=uiString(R.string.chat_return_overview),onClick=onOverview)
                Metric(scope,total,Modifier.weight(1.16f).fillMaxHeight().then(back)
                    .semantics {stateDescription=mix?.let {it.total.formatted()+" tokens"} ?: uiString(R.string.chat_no_record)},
                    compact,turn!=null)
                Metric(if(partial)uiString(R.string.chat_partial_rate) else uiString(R.string.chat_hit_rate),percent,Modifier.weight(1f).semantics {
                    stateDescription=if(rate==null)uiString(R.string.chat_cache_missing) else
                        uiString(R.string.chat_covered, coverage.input.formatted(), coverage.hits.formatted())
                },compact)
                Box(Modifier.size(34.dp),contentAlignment=Alignment.Center){
                    ActionIcon("close",uiString(R.string.chat_collapse_timeline),onClick=close)
                }
            }
            val tint=colors.track.copy(alpha=.11f)
            Spacer(Modifier.fillMaxWidth().height(if(short)4.dp else 6.dp).clip(CircleShape)
                .background(tint).drawBehind {
                    if(figures!=null)stack(figures,colors,0f,0f,size.width,size.height,focus.value)
                })
            val message=when {
                report==null->uiString(R.string.chat_loading)
                mix==null->if(turn==null)uiString(R.string.chat_no_chat_usage) else uiString(R.string.chat_no_turn_usage)
                mix.other>0 && mix.other==mix.total->uiString(R.string.chat_total_only)
                else->null
            }
            Row(Modifier.fillMaxWidth().weight(if(short).8f else 1.18f),verticalAlignment=Alignment.CenterVertically){
                if(message!=null || figures==null || mix==null){
                    Text(message.orEmpty(),style=chatLabel(),color=colors.track,maxLines=1)
                }else {
                    // The legend uses the same inclusive counts as Settings → Last request.
                    // Only the bar itself splits cache and reasoning out of their parent buckets.
                    val n=if(mix.other==0L)4 else 5
                    for(i in 0 until n){
                        val qty=when(i){
                            0->mix.prompt
                            1->mix.cached.takeIf {it>0 || rate!=null}
                            2->mix.completion
                            else->figures[i]
                        }
                        val exact=qty?.formatted() ?: "—"
                        val number=if(short || compact || n==5 || (qty ?: 0L)>=1000000L)
                            qty?.shortCount() ?: "—" else exact
                        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically) {
                            Spacer(Modifier.size(7.dp).background(colors.lanes[i],CircleShape))
                            Spacer(Modifier.width(if(compact)4.dp else 6.dp))
                            if(short){
                                Text(number,Modifier.semantics {stateDescription=chatLabel(kinds[i])+" "+exact},
                                    style=chatLabel().copy(fontSize=11.sp),color=scheme.onSurface,
                                    fontWeight=FontWeight.SemiBold,softWrap=false,maxLines=1)
                            }else{
                                Metric(chatLabel(kinds[i]),number,Modifier.semantics {stateDescription=exact}
                                    .graphicsLayer {alpha=focus.value},compact)
                            }
                        }
                    }
                }
            }
        }
    }
}
