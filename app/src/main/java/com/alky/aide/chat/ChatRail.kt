package com.alky.aide

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

internal data class RailReport(val turns:List<TurnUsage?>) {
    val total=turns.fold(TokenParts()){s,t->if(t==null)s else s+t.parts}
    val coverage=turns.fold(CacheCoverage()){s,t->if(t==null)s else s+t.coverage}
    val estimated=turns.any {it?.estimated==true}
    val reported=turns.count {it!=null}
    val latest=turns.lastOrNull {it!=null}?.last
}

@Composable private fun railReport(index:RailIndex,timeline:ChatTimeline?,thread:String):RailReport? {
    val revision=timeline?.usageEpoch?.intValue
    // Streaming text and remeasuring rows change the height map, not the saved usage keys.
    val offsets=remember(index){index.anchors.map {index.rows[it].offset}}
    val report by produceState<RailReport?>(null,offsets,revision,timeline,thread) {
        value=withContext(Dispatchers.Default){
            RailReport(offsets.mapIndexed {i,offset->
                if(i%64==0)ensureActive()
                timeline?.readUsage(thread,offset)
            })
        }
    }
    return report
}

internal class RailMotion {
    val open=Animatable(0f)
    var pinned by mutableStateOf(false)
    var selectedTurn by mutableStateOf<Int?>(null)
    var dragging by mutableStateOf(false)
    var pull by mutableFloatStateOf(0f)
    fun close(){
        selectedTurn=null
        pinned=false
        pull=0f
    }
}

internal class RailBounds(val width:Dp,val height:Dp) {
    val short=height<345.dp
    val header=if(short)76.dp else 110.dp
    val reserve=header+8.dp
    val chart=(width*.225f).coerceIn(54.dp,98.dp)
    val scale=minOf(1f-(chart-2.dp)/width.coerceAtLeast(1.dp),
        1f-reserve/height.coerceAtLeast(1.dp)).coerceIn(.56f,1f)
    val top=maxOf(reserve,(height*(1f-scale)+reserve)/2)
}

// Scale only the list and its own controls, preserving the exact LazyColumn
// measurements. The input, keyboard insets and navigation stay in screen space.
internal fun Modifier.railTransform(motion:RailMotion,bounds:RailBounds):Modifier=graphicsLayer {
    val t=motion.open.value.coerceIn(0f,1f)
    transformOrigin=TransformOrigin(0f,0f)
    scaleX=1f-(1f-bounds.scale)*t
    scaleY=scaleX
    translationX=-6.dp.toPx()*t
    translationY=bounds.top.toPx()*t
}

private val trackInset=14.dp

private data class RailLayout(val rows:List<ConversationRow>,val layout:LazyListLayoutInfo,
                              val dragging:Boolean,val idle:Boolean)

// An immutable map is safe to carry across workspace switches. Never retain
// the old list, gesture owner or an in-flight height estimator.
internal class RailSnapshot(val index:RailIndex,val width:Dp,val density:Float,val scale:Float,val tools:Boolean)

@Composable private fun rememberRailIndex(rows:List<ConversationRow>,list:LazyListState,motion:RailMotion,
                                           width:Dp,showTools:Boolean,timeline:ChatTimeline?):RailIndex? {
    val density=LocalDensity.current
    val currentRows by rememberUpdatedState(rows)
    val switch=LocalWorkspaceMotion.current
    val published=remember(list,motion,width,density.density,density.fontScale,showTools,timeline){
        mutableStateOf(timeline?.rail?.takeIf {
            it.index.rows===rows && it.width==width && it.density==density.density &&
                it.scale==density.fontScale && it.tools==showTools
        }?.index)
    }
    LaunchedEffect(published){
        if(currentRows.size>=256)switch?.awaitIdle()
        // A new width/thread gets a private cache, even while an old worker
        // finishes cancellation. Initial measured rows precede the first scan.
        val cache=RailHeights(width.value,density.density,density.fontScale,showTools)
        fun idle()=!motion.dragging && !motion.pinned && !list.isScrollInProgress
        snapshotFlow {RailLayout(currentRows,list.layoutInfo,motion.dragging,idle())}.collect {frame->
            if(frame.dragging)return@collect
            cache.observe(frame.rows,frame.layout)
            val changed=published.value?.rows!==frame.rows
            if(!changed && !frame.idle)return@collect
            val next=cache.index(frame.rows)
            // A gesture can begin, or a reply append, while estimating a long
            // transcript. Do not move the user's target under their finger.
            if(currentRows===frame.rows && !motion.dragging && (changed || idle()) && published.value!==next){
                published.value=next
                timeline?.rail=if(frame.rows.size>=256)RailSnapshot(next,width,density.density,density.fontScale,showTools) else null
            }
        }
    }
    // Appending a message preserves the old targets until the new map is
    // ready. Never use a recycled map to seek in a replaced transcript.
    return published.value?.takeIf {
        it.rows===currentRows || (it.rows.size<=rows.size && it.rows.first()===rows.first())
    }
}

@Composable internal fun BoxScope.ChatRail(
    rows:List<ConversationRow>,list:LazyListState,timeline:ChatTimeline?,thread:String,
    scene:GraphicsLayer?,bottom:Dp,usage:ContextUsage?,
    motion:RailMotion,bounds:RailBounds,scrollMotion:ScrollMotion?,showTools:Boolean,onSeek:(Boolean)->Unit
) {
    if(rows.isEmpty())return
    val index=rememberRailIndex(rows,list,motion,bounds.width,showTools,timeline) ?: return
    var dragging by motion::dragging
    var pinned by motion::pinned
    var pull by motion::pull
    var selected by motion::selectedTurn
    if(index.count==0){
        LaunchedEffect(motion){motion.close();motion.open.snapTo(0f)}
        return
    }
    var position by remember(motion){mutableFloatStateOf(1f)}
    var seek by remember(motion){mutableStateOf<Float?>(null)}
    val currentIndex by rememberUpdatedState(index)
    val lastSeek=remember(list){mutableStateOf<Pair<Int,Float>?>(null)}
    val seekCallback by rememberUpdatedState(onSeek)
    val touch=LocalTouch.current
    val active=dragging || pinned
    val open=motion.open
    LaunchedEffect(motion){
        snapshotFlow {if(dragging)pull else if(pinned)1f else 0f}.collect {target->
            if(target!=open.targetValue)launch(start=CoroutineStart.UNDISPATCHED){
                open.animateTo(target,panelSpring())
            }
        }
    }
    val rendering by remember(open){derivedStateOf {open.value>.001f}}
    val pressed=animateFloatAsState(if(active)1f else 0f,tween(175),label="交互节点")
    val chosen by remember(index,motion){derivedStateOf {index.turn(position)}}
    val selection=selected?.takeIf {it in 0 until index.count}
    val finger=remember(index,motion){derivedStateOf {if(dragging || pinned)position else null}}
    val colors=rememberRailColors()
    fun close(){
        if(pinned)touch?.play(TouchCue.Close)
        motion.close()
    }
    BackHandler(pinned){close()}
    LaunchedEffect(list,motion,pinned){
        if(!pinned)return@LaunchedEffect
        // A fling can start and stop between frames. Consume the gesture start itself.
        launch {
            list.interactionSource.interactions.collect {event->
                if(event is DragInteraction.Start)selected=null
            }
        }
        snapshotFlow {if(!dragging && selected==null)currentIndex.progress(list) else null}.collect {p->
            if(p!=null)position=p
        }
    }
    // Drawing tracks every offset. Semantics only change when crossing a turn.
    // While scrubbing, coalesce input samples and seek directly to the measured row.
    LaunchedEffect(list,motion){
        snapshotFlow {seek}.collect {pending->
            if(pending==null)return@collect
            withFrameNanos {}
            val p=seek ?: return@collect
            val map=currentIndex
            val mapped=map.target(p)
            val row=mapped.toInt().coerceIn(0,map.rows.lastIndex)
            seekCallback(p>=1f)
            // Never force a synchronous measure in the gesture frame.
            // Use the frozen height map until the target has actually laid out.
            val portion=if(p>=1f)0f else mapped-row
            lastSeek.value=if(dragging && portion>0f)row to portion else null
            val visible=list.layoutInfo.visibleItemsInfo.firstOrNull {it.index==row}
            val pixels=visible?.size ?: map.rowHeight(row).roundToInt()
            val targetOffset=(portion*pixels).roundToInt().coerceIn(0,(pixels-1).coerceAtLeast(0))
            if(list.firstVisibleItemIndex!=row || list.firstVisibleItemScrollOffset!=targetOffset || p>=1f)
                list.requestScrollToItem(row,targetOffset)
            if(seek==p)seek=null
        }
    }
    // Refine a fractional destination once when the asynchronous Markdown
    // layout is ready. Stop immediately if the user starts a different gesture.
    LaunchedEffect(list,dragging){
        if(dragging || lastSeek.value==null)return@LaunchedEffect
        repeat(2){withFrameNanos {}}
        val (row,portion)=lastSeek.value ?: return@LaunchedEffect
        lastSeek.value=null
        if(list.firstVisibleItemIndex!=row || list.isScrollInProgress || seek!=null)return@LaunchedEffect
        val initial=list.firstVisibleItemScrollOffset
        repeat(4){
            withFrameNanos {}
            if(list.isScrollInProgress || list.firstVisibleItemIndex!=row ||
                list.firstVisibleItemScrollOffset!=initial || seek!=null)return@LaunchedEffect
        }
        val size=list.layoutInfo.visibleItemsInfo.firstOrNull {it.index==row}?.size ?: return@LaunchedEffect
        val exact=(size*portion).roundToInt()
        if(abs(initial-exact)>1)list.requestScrollToItem(row,exact)
    }
    var origin by remember {mutableStateOf(Offset.Zero)}
    val originOfScene=remember { {origin} }
    Box(Modifier.matchParentSize().padding(bottom=bottom).onGloballyPositioned {
        origin=it.positionOnScreen()
    }){
        val railBounds=Modifier.align(AbsoluteAlignment.CenterRight).absoluteOffset(x=12.dp).padding(vertical=5.dp).fillMaxHeight()
        val appear by remember(motion){derivedStateOf {pinned || pull>.01f}}
        val report=if(appear || rendering)railReport(index,timeline,thread) else null
        if(appear || rendering){
            Box(Modifier.align(AbsoluteAlignment.TopLeft).padding(top=3.dp).fillMaxWidth()
                .height(bounds.header).graphicsLayer {
                    val t=open.value.coerceIn(0f,1f)
                    val visible=((t-.14f)/.86f).coerceIn(0f,1f)
                    alpha=visible*visible*(3f-2f*visible)
                    transformOrigin=TransformOrigin(1f,0f)
                    scaleX=.93f+.07f*t
                    scaleY=.80f+.20f*t
                    translationY=-20.dp.toPx()*(1f-t)
                }){
                UsagePanel(report,selection,usage,colors,scene,originOfScene,bounds,onOverview={selected=null}){close()}
            }
        }
        val preview by remember(motion){derivedStateOf {dragging && !pinned && pull<.08f}}
        AnimatedVisibility(preview,
            Modifier.align(AbsoluteAlignment.TopRight).padding(top=5.dp,end=29.dp).widthIn(max=296.dp),
            enter=fadeIn(tween(105))+slideInHorizontally(panelSpring()){it/5},
            exit=fadeOut(tween(105))+slideOutHorizontally(tween(145)){it/6}){
            RailPreview(chosen,index.title(chosen),scene,originOfScene)
        }
        RailChart(railBounds.width(bounds.chart),index,list,bounds,colors,report,open.asState(),pressed,finger,trackInset,rememberUpdatedState(selection))
        val progress by remember(index){derivedStateOf {
            if(dragging || pinned)chosen else index.turn(index.progress(list))
        }}
        val handle=if(pinned)bounds.chart else 28.dp
        Box(railBounds.padding(top=if(pinned)bounds.reserve else 0.dp).width(handle)
            .semantics {
                contentDescription=uiString(R.string.chat_timeline)
                stateDescription=when {
                    pinned && selection==null->uiString(R.string.chat_turn_sum, index.count)
                    else->uiString(R.string.chat_turn_of, (selection ?: progress)+1, index.count)
                }
                progressBarRangeInfo=ProgressBarRangeInfo(progress.toFloat(),0f..(index.count-1).coerceAtLeast(1).toFloat())
                setProgress {requested->
                    val turn=requested.roundToInt().coerceIn(0,index.count-1)
                    if(pinned)selected=turn
                    val p=index.point(turn)
                    position=p;seek=p;true
                }
                onClick(if(pinned)uiString(R.string.chat_collapse_usage) else uiString(R.string.chat_expand_usage)){
                    if(pinned)close() else {selected=null;position=index.progress(list);pinned=true;touch?.play(TouchCue.Open)}
                    true
                }
            }
            .pointerInput(list,touch,motion){
                awaitEachGesture {
                    val down=awaitFirstDown()
                    down.consume()
                    val edge=min(trackInset.toPx(),size.height*.3f)
                    val distance=(size.height-2*edge).coerceAtLeast(1f)
                    val wasOpen=pinned
                    if(!wasOpen)selected=null
                    val start=if(wasOpen)position else currentIndex.progress(list)
                    val range=currentIndex.visible(list)
                    val at=(down.position.y-edge)/distance
                    val onWindow=wasOpen && at in range.start..range.endInclusive
                    val grab=when {
                        onWindow->range.start*distance+edge-down.position.y
                        !wasOpen->(start*distance+edge-down.position.y).takeIf {abs(it)<18.dp.toPx()} ?: 0f
                        else->0f
                    }
                    var previousY=down.position.y
                    val slop=viewConfiguration.touchSlop
                    val travel=58.dp.toPx()
                    var expanded=wasOpen
                    var previous=currentIndex.turn(start)
                    var moved=false
                    position=start
                    pull=if(wasOpen)1f else 0f
                    dragging=true
                    try {
                        while(true){
                            val event=awaitPointerEvent()
                            val change=event.changes.singleOrNull() ?: break
                            if(change.id!=down.id || change.isConsumed)break
                            val dx=down.position.x-change.position.x
                            val dy=change.position.y-down.position.y
                            change.consume()
                            if(!moved && max(abs(dx),abs(dy))>=slop)moved=true
                            if(moved){
                                val amount=((abs(dx)-slop).coerceAtLeast(0f)/travel).coerceIn(0f,1f)
                                pull=if(wasOpen)1f-(if(dx<0)amount else 0f) else if(dx>0)amount else 0f
                                val wideNow=pull>(if(expanded).32f else .52f)
                                if(expanded!=wideNow){
                                    expanded=wideNow
                                    touch?.play(if(expanded)TouchCue.Open else TouchCue.Close)
                                }
                            }
                            if(!moved && !change.pressed && wasOpen){
                                val map=currentIndex
                                val hit=map.hit(at.coerceIn(0f,1f),10.dp.toPx()/distance)
                                selected=hit?.takeUnless {it==selected}
                                selected?.let {
                                    position=map.point(it)
                                    seek=position
                                    touch?.play(TouchCue.Detent)
                                }
                            }
                            if(moved && abs(dy)>=slop){
                                val map=currentIndex
                                val y=change.position.y
                                val raw=((y+grab-edge)/distance).coerceIn(0f,1f)
                                val p=when {
                                    y>=size.height-1->1f
                                    y<=1f->0f
                                    else->map.snap(raw,5.dp.toPx()/distance)
                                }
                                if(position!=p)
                                    scrollMotion?.scrub(y-previousY,map.documentHeight/distance)
                                previousY=y
                                val now=map.turn(p)
                                if(now!=previous)touch?.play(TouchCue.Detent)
                                previous=now
                                if(wasOpen && expanded)selected=now
                                if(position!=p){
                                    position=p
                                    seek=p
                                }
                            }
                            if(!change.pressed){
                                if(!moved && !wasOpen){expanded=true;touch?.play(TouchCue.Open)}
                                if(!expanded)selected=null
                                pinned=expanded
                                break
                            }
                        }
                    }finally{
                        dragging=false
                        pull=if(pinned)1f else 0f
                    }
                }
            })
    }
}
