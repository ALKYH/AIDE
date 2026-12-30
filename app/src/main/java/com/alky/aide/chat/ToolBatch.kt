package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.animation.core.*
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainHeight
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class ToolKind(val turn:String,val family:String,val batch:String="",val start:Long=0,
    val familyBatch:Boolean=false,val hasPrelude:Boolean=false,val state:String="")

private const val readFamily="文件读取"
// For grouping and compact receipts only. Never use this to grant permission.
internal fun isReadTool(name:String)=name in inspectTools || when(name){
    "list_root","git_review",previewFileTool,readSkillTool,listPythonTools,
    "sandbox_inspect","sandbox_frame","skydive_observe"->true
    else->false
}
internal fun toolFamily(name:String):String=when{
    name.isEmpty() || name==createFlowTool || name==publishSchemeTool || name==askUserTool || name==planTool || name==codexPlanTool->""
    isReadTool(name)->readFamily
    name==manageSkillTool->"技能"
    name=="terminal_command" || name==termuxPackagesTool->"终端操作"
    else->toolGroups.entries.firstOrNull {name in it.value}?.key ?: name
}
internal data class GroupedTranscript(val rows:List<ConversationRow>,val batches:Map<Int,List<String>>)

// Cache the full timeline separately from the compact assistant. On append,
// only its last group can absorb new calls or hand over the undo action.
internal class TimelineGroups {
    private var previous:List<ConversationRow>?=null
    private var result=GroupedTranscript(emptyList(),emptyMap())

    fun snapshot()=TimelineGroups().also {
        it.previous=previous
        it.result=result
    }

    fun read(newestFirst:List<ConversationRow>,kindOf:(String)->ToolKind):GroupedTranscript {
        val old=previous
        if(old===newestFirst)return result
        val rows=newestFirst.asReversed()
        // ConversationRows only shares objects across verified prefix appends.
        val cut=if(old!=null && old.size>=2 && rows.size>old.size && rows[old.size-2]===old[1])
            rows.binarySearchBy(result.rows.last().offset){it.offset} else -1
        result=if(cut>0){
            val tail=groupTools(rows.subList(cut,rows.size),kindOf)
            val cells=ArrayList<ConversationRow>(result.rows.size-1+tail.rows.size)
            cells.addAll(result.rows.subList(0,result.rows.lastIndex))
            cells.addAll(tail.rows)
            val head=rows[cut].offset
            val batches=if(head !in result.batches && tail.batches.isEmpty())result.batches
                else (result.batches-head)+tail.batches
            GroupedTranscript(cells,batches)
        }else groupTools(rows,kindOf)
        previous=newestFirst
        return result
    }
}

/** Only mixed batches need an exclusive key. Same-family batches can extend an adjacent group. */
internal fun groupTools(rows:List<ConversationRow>,kindOf:(String)->ToolKind):GroupedTranscript {
    val cells=ArrayList<ConversationRow>(rows.size)
    val groups=mutableMapOf<Int,MutableList<String>>()
    // Old transcripts use an exclusive batch id even for a list/read/Git mix.
    // Normalize only wholly read-only batches. A mixed action must stay intact.
    val mixed by lazy(LazyThreadSafetyMode.NONE){
        buildSet {
            for(row in rows)if(row.role=="工具" && row.body.startsWith('@')){
                val kind=kindOf(row.body.drop(1))
                if(kind.batch.isNotEmpty() && kind.family!=readFamily)add(kind.batch)
            }
        }
    }
    var previous:ToolKind?=null
    for(row in rows){
        val id=if(row.role=="工具" && row.body.startsWith('@'))row.body.drop(1) else null
        val raw=id?.let(kindOf)?.takeIf {it.turn.isNotBlank() && it.family.isNotBlank()}
        val kind=if(raw!=null && raw.family==readFamily && raw.batch.isNotEmpty() && raw.batch !in mixed)
            raw.copy(batch="",familyBatch=true) else raw
        val prior=previous
        val join=kind!=null && !kind.hasPrelude && prior!=null && prior.turn==kind.turn && kind.batch==prior.batch &&
            (kind.batch.isNotEmpty() || prior.family==kind.family)
        if(join){
            val head=cells.last()
            groups.getOrPut(head.offset){mutableListOf(head.body.drop(1))}.add(checkNotNull(id))
            cells[cells.lastIndex]=head.copy(undoOffset=row.undoOffset)
        }else{
            cells+=row
            if(kind!=null && (kind.familyBatch || kind.batch.isNotEmpty()))groups[row.offset]=mutableListOf(checkNotNull(id))
        }
        previous=kind
    }
    return GroupedTranscript(cells,groups)
}

private const val deckLimit=5
internal fun toolDeckOpen(size:Int,choice:Boolean?,approval:Boolean)=approval || (choice ?: (size<=deckLimit))

// Keep the latest receipt pinned. Page through at most four others without
// mounting any off-page log readers. Zero follows new calls as they arrive.
internal fun toolPage(size:Int,before:Int,focus:Int=-1):IntRange {
    val latest=size-1
    val count=deckLimit-1
    var end=if(before in 1..latest)before else latest
    if(focus in 0 until latest && focus !in (end-count) until end)end=minOf(latest,focus+count)
    return maxOf(0,end-count) until end
}

private class ToolStats(ids:List<String>,timeline:ChatTimeline){
    var reads=true
    var done=0
    var failed=0
    var stopped=0
    val active=mutableSetOf<String>()
    init {
        for(id in ids){
            val kind=timeline.toolKind(id)
            if(kind.family!=readFamily)reads=false
            when(kind.state){
                "ok"->done++
                "failed"->failed++
                "stopped"->stopped++
                "running"->active+=id
            }
        }
    }
}

@Composable private fun toolStats(timeline:ChatTimeline,ids:List<String>):ToolStats {
    var revision by remember(timeline){mutableIntStateOf(0)}
    val stats=remember(timeline,ids,revision){ToolStats(ids,timeline)}
    // At most one listener per live deck, including hidden calls. Snapshots
    // cache membership only, never a count of completed or failed operations.
    val active=stats.active
    if(active.isNotEmpty())DisposableEffect(timeline,active){
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,key->
            if(key!=null && key.startsWith("call.")){
                val id=key.removePrefix("call.")
                if(id in active && timeline.refreshToolState(id)!="running")revision++
            }
        }
        timeline.prefs.registerOnSharedPreferenceChangeListener(listener)
        if(active.count {timeline.refreshToolState(it)!="running"}>0)revision++
        onDispose {timeline.prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    return stats
}

@Composable internal fun ToolBatch(ids:List<String>,timeline:ChatTimeline,pending:String?,selected:String?,
    viewport:Dp,bottomInset:Dp,toggle:(String)->Unit){
    val theme=MiuixTheme.colorScheme
    val touch=LocalTouch.current
    var choice by rememberSaveable(ids.first()){mutableStateOf<Boolean?>(null)}
    var before by rememberSaveable(ids.first()){mutableIntStateOf(0)}
    val approval=pending!=null && pending in ids
    val open=toolDeckOpen(ids.size,choice,approval)
    val newest=ids.last()
    val palette=androidx.compose.material3.MaterialTheme.colorScheme
    val transition=updateTransition(open,label="工具堆叠")
    val spread=transition.animateFloat(transitionSpec={tween(if(targetState)440 else 370,easing=FastOutSlowInEasing)},
        label="卡片间距"){if(it)1f else 0f}
    val rotation=transition.animateFloat(transitionSpec={panelSpring()},label="工具组箭头"){if(it)180f else 0f}
    val focus=if(approval)pending else selected
    val page=toolPage(ids.size,before,if(focus==null || focus==newest)-1 else ids.indexOf(focus))
    val stats=toolStats(timeline,ids)
    val count=if(stats.reads)uiString(R.string.chat_read_count, ids.size) else uiString(R.string.chat_call_count, ids.size)
    val progress=buildList {
        if(stats.done>0)add(uiString(R.string.chat_done_count, stats.done))
        if(stats.active.isNotEmpty())add(if(approval)uiString(R.string.chat_awaiting_approval) else uiString(R.string.chat_active_count, stats.active.size))
        if(stats.stopped>0)add(uiString(R.string.chat_stopped_count, stats.stopped))
    }.joinToString(" · ")
    val failure=if(stats.failed==0)"" else uiString(R.string.chat_failed_count, stats.failed)
    // A collapsed group still receives live calls. Retain the former cover only
    // long enough to tuck it underneath the incoming one.
    var front by remember {mutableStateOf(newest)}
    val spreadOut=open || transition.currentState || transition.isRunning
    val replacing=!spreadOut && front!=newest && front in ids
    val retiring=remember(newest){Animatable(if(replacing)1f else 0f)}
    LaunchedEffect(newest,open){
        if(replacing){
            retiring.animateTo(0f,tween(310))
        }
        front=newest
    }
    LaunchedEffect(open,selected,newest){
        if(!open && selected!=null && selected!=newest && selected in ids)toggle(selected)
    }
    // On the sixth call fold the five cards already on screen into the
    // new cover, without first evicting the oldest or inserting a pager.
    var previousCards by remember(ids.first()){mutableStateOf<List<String>>(emptyList())}
    var paging by remember(ids.first()){mutableStateOf(false)}
    val shown=when{
        open -> page.map {ids[it]}+newest
        spreadOut -> previousCards.filter {it!=newest && it in ids}+newest
        replacing -> listOf(front,newest)
        else -> listOf(newest)
    }
    val handoff=!open && spreadOut && shown.size>1 && previousCards.lastOrNull()!=newest
    if(open)SideEffect {previousCards=shown;paging=ids.size>deckLimit}
    var introduced by rememberSaveable(ids.first()){mutableStateOf(false)}
    val joining=remember(ids.first()){
        val head=timeline.toolKind(ids.first())
        ids.size>1 && head.batch.isEmpty() && !head.familyBatch &&
            (timeline.seen(ids.first()) || System.currentTimeMillis()-head.start>160)
    }
    val reveal=remember(ids.first()){
        val recentCall=timeline.arrival(ids.last())!=null
        Animatable(if(!introduced && recentCall)0f else 1f)
    }
    LaunchedEffect(reveal){
        if(reveal.value<1f)reveal.animateTo(1f,tween(360+shown.size.coerceAtMost(6)*56,easing=FastOutSlowInEasing))
        introduced=true
    }
    // Converting a visible single into a group must not clip the first card away.
    val header=if(joining)Modifier.clipToBounds().layout {measurable,constraints->
        val child=measurable.measure(constraints)
        val h=(child.height*reveal.value).roundToInt()
        layout(child.width,h){child.placeRelativeWithLayer(0,h-child.height){alpha=reveal.value}}
    } else Modifier
    Card(Modifier.fillMaxWidth().padding(vertical=4.dp).graphicsLayer {
        if(!joining){
            val p=reveal.value
            alpha=(p*1.8f).coerceAtMost(1f)
            transformOrigin=androidx.compose.ui.graphics.TransformOrigin(.16f,0f)
            scaleX=.94f+.06f*p
            scaleY=.9f+.1f*p
            translationY=14.dp.toPx()*(1f-p)
        }
    }.drawWithCache {
        val path=Path()
        val radius=CornerRadius(20.dp.toPx())
        onDrawWithContent {
            val p=reveal.value
            if(joining){
                drawRoundRect(palette.surfaceContainerLow,cornerRadius=radius,alpha=p)
                drawContent()
            }else if(p>=1f)drawContent() else{
                path.reset()
                path.addRoundRect(RoundRect(Rect(0f,0f,size.width,size.height*p),radius))
                clipPath(path){this@onDrawWithContent.drawContent()}
            }
        }
    },colors=CardDefaults.defaultColors(color=if(joining)androidx.compose.ui.graphics.Color.Transparent else palette.surfaceContainerLow)){
        IconButton(onClick={
            if(approval)return@IconButton
            if(open && selected!=null && selected in ids && selected!=newest)toggle(selected)
            before=0
            choice=!open
            touch?.play(if(open)TouchCue.Close else TouchCue.Open)
        },modifier=header.fillMaxWidth().semantics {
            contentDescription=if(open)uiString(R.string.chat_tool_group_hide) else uiString(R.string.chat_tool_group_show)
            stateDescription=listOf(count,progress,failure).filter {it.isNotEmpty()}.joinToString("，")
        },enabled=!approval,minHeight=40.dp){
            Row(Modifier.fillMaxWidth().padding(horizontal=17.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(9.dp)){
                val labelStyle=chatLabel().copy(fontSize=11.sp)
                Text(count,style=chatLabel(),color=theme.onSurface,maxLines=1)
                Text(progress,Modifier.weight(1f),style=labelStyle,
                    color=theme.onSurfaceVariantSummary,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(failure.isNotEmpty())Text(failure,style=labelStyle,color=palette.error,maxLines=1)
                Box(Modifier.graphicsLayer {rotationZ=rotation.value}){Glyph("down",16,tint=theme.onSurfaceVariantSummary)}
            }
        }
        ToolDeck(spread,retiring,ids.size,replacing,handoff,if(joining)reveal.asState() else null){
            if(spreadOut && (if(open)ids.size>deckLimit else paging)){
                val hit=if(open)Modifier else Modifier.blockExitingPanel()
                Row(hit.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
                    fun jump(end:Int){
                        if(selected!=null && selected in ids && selected!=newest)toggle(selected)
                        before=if(end>=ids.lastIndex)0 else end
                        touch?.play(TouchCue.Detent)
                    }
                    ActionIcon("back",uiString(R.string.chat_earlier_tools),page.first>0 && !approval){jump(page.first)}
                    Text(uiString(R.string.chat_tool_history, page.first+1, page.last+1, ids.lastIndex),style=chatLabel(),
                        color=theme.onSurfaceVariantSummary,maxLines=1)
                    ActionIcon("right",uiString(R.string.chat_newer_tools),page.last<ids.lastIndex-1 && !approval){
                        jump(page.last+deckLimit)
                    }
                }
            }
            shown.forEachIndexed {i,id->key(id){
                val delay=remember(id){
                    val start=timeline.toolKind(id).start
                    var first=i
                    while(first>0 && i-first<5 && start-timeline.toolKind(shown[first-1]).start in 0..160)first--
                    if(!open)0 else (i-first)*68
                }
                val touchable=if(open || id==newest)Modifier else Modifier.blockExitingPanel()
                val veil=Modifier.drawWithCache {
                    val margin=4.dp.toPx()
                    val start=Offset(0f,margin)
                    val rect=Size(size.width,(size.height-2*margin).coerceAtLeast(0f))
                    val corner=CornerRadius(20.dp.toPx())
                    val stroke=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx())
                    val gradient=androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to palette.surface.copy(alpha=.25f),.48f to palette.surface.copy(alpha=.38f),
                        .68f to palette.surface,1f to palette.surface)
                    onDrawWithContent {
                        drawContent()
                        val fold=if(replacing)1f-retiring.value else 1f-spread.value
                        if(fold>0f){
                            // The summary fades first. Keep the header visible until
                            // it is covered and separate overlapping edges in both themes.
                            if(id!=newest){
                                drawRoundRect(gradient,start,rect,corner,alpha=(fold*2.7f).coerceAtMost(1f))
                                drawRoundRect(palette.surface,start,rect,corner,alpha=((fold-.38f)*2.4f).coerceIn(0f,1f))
                            }
                            drawRoundRect(palette.onSurface,start,rect,corner,
                                alpha=.09f*(fold*3f).coerceAtMost(1f),style=stroke)
                        }
                    }
                }
                Box(touchable.then(veil)){
                    ToolActivityCard(id,timeline,toolRecord(timeline,id),pending==id,selected==id,viewport,
                        nested=true,stagger=delay,bottomInset=bottomInset){toggle(id)}
                }
            }}
        }
    }
}

/** The newest child never leaves the layout. Fold the others behind it, then
 * release their log readers and paint just the two exposed edges at rest. */
@Composable private fun ToolDeck(spread:State<Float>,retiring:Animatable<Float,AnimationVector1D>,
    count:Int,replacing:Boolean,handoff:Boolean,joining:State<Float>?,content:@Composable ()->Unit){
    val colors=androidx.compose.material3.MaterialTheme.colorScheme
    val depth=(count-1).coerceIn(0,2)
    val gap=8.dp
    val inset=Modifier.layout {measurable,limits->
        val p=joining?.value ?: 1f
        val x=(8.dp.toPx()*p).roundToInt().coerceAtMost(limits.maxWidth/2)
        val y=(6.dp.toPx()*p).roundToInt()
        val child=measurable.measure(limits.copy(minWidth=0,maxWidth=limits.maxWidth-2*x))
        layout(limits.maxWidth,limits.constrainHeight(child.height+y)){child.placeRelative(x,0)}
    }
    Layout(content=content,modifier=Modifier.fillMaxWidth().then(inset)
        .clipToBounds().drawWithCache {
            val corner=CornerRadius(20.dp.toPx())
            val stroke=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx())
            onDrawBehind {
                val fold=1f-spread.value
                if(fold>0f){
                    val edge=gap.toPx()*fold
                    for(level in depth downTo 1){
                        val inset=level*12.dp.toPx()*fold
                        val bottom=size.height-4.dp.toPx()-(depth-level)*edge
                        val h=minOf(54.dp.toPx(),bottom)
                        val start=Offset(inset,bottom-h)
                        val extent=Size((size.width-2*inset).coerceAtLeast(0f),h)
                        val opacity=(fold*1.4f).coerceAtMost(1f)
                        drawRoundRect(if(level==1)colors.surfaceContainerHigh else colors.surfaceContainerHighest,
                            start,extent,corner,alpha=opacity)
                        drawRoundRect(colors.onSurface,start,extent,corner,alpha=.065f*opacity,style=stroke)
                    }
                }
            }
        }){items,limits->
        val loose=limits.copy(minHeight=0)
        val cards=items.map {it.measure(loose)}
        val front=cards.last()
        val travel=cards.sumOf {it.height}-front.height
        val t=spread.value.coerceIn(0f,1f)
        // A newly arriving cover takes over the previous cover's slot during
        // auto-fold. Never allocate a sixth row for a single frame.
        val shared=if(handoff)cards[cards.lastIndex-1].height else 0
        val y=(travel-shared)*t
        val edge=gap.toPx()*(1f-t)
        val incoming=if(handoff)front.height*(1f-t) else front.height.toFloat()
        val height=limits.constrainHeight((travel*t+incoming+edge*depth).roundToInt())
        layout(limits.maxWidth,height){
            var expandedY=0
            cards.forEachIndexed {index,card->
                val level=cards.lastIndex-index
                if(level==0)card.placeRelative(0,y.roundToInt())
                else {
                    val layer=level.coerceAtMost(3)
                    val lag=.09f*(layer-1)
                    val progress=if(replacing)retiring.value else ((t-lag)/(1f-lag)).coerceIn(0f,1f)
                    val behind=(front.height-card.height)+edge*minOf(level,2)
                    val top=if(replacing)behind*(1f-progress) else behind+(expandedY-behind)*progress
                    card.placeRelativeWithLayer(0,top.roundToInt()){
                        transformOrigin=androidx.compose.ui.graphics.TransformOrigin(.5f,1f)
                        scaleX=1f-.06f*layer*(1f-progress)
                        scaleY=1f-.05f*layer*(1f-progress)
                        alpha=if(replacing)progress else (progress*3f).coerceAtMost(1f)
                    }
                }
                expandedY+=card.height
            }
        }
    }
}
