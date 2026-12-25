package com.alky.aide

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
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class ToolKind(val turn:String,val family:String,val batch:String="",val start:Long=0,
    val familyBatch:Boolean=false,val hasPrelude:Boolean=false)
internal fun toolFamily(name:String):String=when(name){
    "",publishSchemeTool,askUserTool,planTool,codexPlanTool->""
    readSkillTool,manageSkillTool->"技能"
    "list_root"->"文件读取"
    "terminal_command",termuxPackagesTool->"终端操作"
    "git_review"->"Git 检查"
    else->toolGroups.entries.firstOrNull {name in it.value}?.key ?: name
}
internal data class GroupedTranscript(val rows:List<ConversationRow>,val batches:Map<Int,List<String>>)

// Cache the full timeline separately from the compact assistant. On append,
// only its last group can absorb new calls or hand over the undo action.
internal class TimelineGroups {
    private var previous:List<ConversationRow>?=null
    private var result=GroupedTranscript(emptyList(),emptyMap())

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
    var previous:ToolKind?=null
    for(row in rows){
        val id=if(row.role=="工具" && row.body.startsWith('@'))row.body.drop(1) else null
        val kind=id?.let(kindOf)?.takeIf {it.turn.isNotBlank() && it.family.isNotBlank()}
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

@Composable internal fun ToolBatch(ids:List<String>,timeline:ChatTimeline,pending:String?,selected:String?,
    viewport:Dp,bottomInset:Dp,toggle:(String)->Unit){
    val theme=MiuixTheme.colorScheme
    val touch=LocalTouch.current
    var open by rememberSaveable(ids.first()){mutableStateOf(true)}
    var all by rememberSaveable(ids.first()){mutableStateOf(false)}
    val newest=ids.last()
    val palette=androidx.compose.material3.MaterialTheme.colorScheme
    val transition=updateTransition(open,label="工具堆叠")
    val spread=transition.animateFloat(transitionSpec={tween(if(targetState)440 else 370,easing=FastOutSlowInEasing)},
        label="卡片间距"){if(it)1f else 0f}
    val rotation=transition.animateFloat(transitionSpec={panelSpring()},label="工具组箭头"){if(it)180f else 0f}
    val recent=ids.takeLast(6)
    LaunchedEffect(pending,ids,selected){
        if(selected in ids && selected !in recent)all=true
        if(pending in ids){
            if(pending !in recent)all=true
            open=true
        }
    }
    // A collapsed group still receives live calls. Retain the former cover only
    // long enough to tuck it underneath the incoming one.
    var front by remember {mutableStateOf(newest)}
    val spreadOut=open || transition.currentState || transition.isRunning
    val replacing=!spreadOut && front!=newest && front in ids
    val retiring=remember(newest){Animatable(if(replacing)1f else 0f)}
    LaunchedEffect(newest,open){
        if(replacing){
            if(selected==front)toggle(front)
            retiring.animateTo(0f,tween(310))
        }
        front=newest
    }
    val shown=when{
        spreadOut -> recent
        replacing -> listOf(front,newest)
        else -> listOf(newest)
    }
    val label=remember(ids){
        ids.map {timeline.toolKind(it).family}.distinct().singleOrNull()
            ?.takeIf {it in toolGroups || it=="终端操作"} ?: "工具组"
    }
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
            if(open && selected!=null && selected in ids && selected!=newest)toggle(selected)
            open=!open
            touch?.play(if(open)TouchCue.Open else TouchCue.Close)
        },modifier=header.fillMaxWidth().semantics {
            contentDescription=if(open)"收起工具组" else "展开工具组"
            stateDescription="$label，${ids.size} 项"
        },minHeight=40.dp){
            Box(Modifier.fillMaxWidth().padding(horizontal=17.dp),contentAlignment=Alignment.CenterEnd){
                Box(Modifier.graphicsLayer {rotationZ=rotation.value}){Glyph("down",16,tint=theme.onSurfaceVariantSummary)}
            }
        }
        ToolDeck(spread,retiring,ids.size,replacing,if(joining)reveal.asState() else null){
            if(spreadOut && ids.size>recent.size){
                val earlier=ids.dropLast(recent.size)
                Column(if(open)Modifier else Modifier.blockExitingPanel()){
                    PanelExpansion(!all){SettingsAction("查看前 ${earlier.size} 项"){all=true}}
                    PanelExpansion(all){
                        Column {
                            earlier.forEach {id->key(id){
                                ToolActivityCard(id,timeline,toolRecord(timeline,id),pending==id,selected==id,viewport,
                                    nested=true,bottomInset=bottomInset){toggle(id)}
                            }}
                        }
                    }
                }
            }
            shown.forEachIndexed {i,id->key(id){
                val delay=remember(id){
                    val start=timeline.toolKind(id).start
                    var first=i
                    while(first>0 && i-first<5 && start-timeline.toolKind(shown[first-1]).start in 0..160)first--
                    if(replacing)0 else (i-first)*68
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
    count:Int,replacing:Boolean,joining:State<Float>?,content:@Composable ()->Unit){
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
        val y=travel*t
        val edge=gap.toPx()*(1f-t)
        val height=limits.constrainHeight((y+front.height+edge*depth).roundToInt())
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
