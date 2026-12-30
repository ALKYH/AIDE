package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable internal fun TurnThought(timeline:ChatTimeline,offset:Int){
    val thread=timeline.thread
    val active=timeline.thinking.value?.takeIf {it.offset==offset && it.thread==thread}
    val turn=remember(thread,offset,active){
        active?.turn ?: timeline.prefs.getString(timeline.turnKey(offset),null)
    }
    ChatSlot(turn){id->
        key(id){
            val parts=if(active!=null && active.turn==id)active.parts.collectAsState().value
                else remember(id,active){
                    val saved=timeline.prefs.getString("summaryParts.$id",null)
                    if(saved!=null)decodeParts(saved)
                    else timeline.prefs.getString("summary.$id",null)?.let {listOf(SummaryPart(false,it))}.orEmpty()
                }
            val waiting=active?.waiting?.collectAsState()?.value==true
            val streaming=active?.streaming?.collectAsState()?.value==true
            val progressAt=active?.progressAt?.collectAsState()?.value ?: 0L
            ThoughtParts(parts,streaming,waiting,progressAt)
        }
    }
}

@Composable internal fun ThoughtParts(parts:List<SummaryPart>,live:Boolean,waiting:Boolean,progressAt:Long){
    if(parts.isEmpty() && waiting)ThoughtTicker("",false,true)
    parts.forEachIndexed {i,part->
        val latest=i==parts.lastIndex
        key(i,part.progress){
            ThoughtTicker(part.body,latest && live,latest && waiting,
                if(latest)progressAt else 0L,part.progress)
        }
    }
}

@Composable internal fun ThoughtTicker(text:String,live:Boolean,waiting:Boolean,progressAt:Long=0L,progress:Boolean=false){
    val theme=MiuixTheme.colorScheme
    val touch=LocalTouch.current
    val available=text.isNotBlank()
    var expanded by rememberSaveable {mutableStateOf(false)}
    var settling by remember {mutableStateOf(live)}
    var previousLive by remember {mutableStateOf(live)}
    // Give the last line a short landing interval. Never replay on reopening
    // history and never close a transcript opened after the reply arrived.
    LaunchedEffect(live,progressAt){
        val ended=previousLive && !live
        previousLive=live
        if(live)settling=true
        else {
            if(ended)expanded=false
            val remaining=if(progressAt==0L)0L else 650L-(System.nanoTime()-progressAt)/1_000_000L
            val hold=maxOf(if(ended)340L else 0L,remaining.coerceIn(0L,650L))
            if(hold>0L){
                settling=true
                delay(hold)
            }
            settling=false
        }
    }
    val preview=(live || settling) && available && !expanded
    val arrow=animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="摘要展开")
    val muted=lerp(theme.onSurface,theme.onSurfaceVariantSummary,.83f)
    val label=when {
        !available || (waiting && !live && !settling && !expanded)->uiString(R.string.chat_wait_reply)
        progress->if(live)uiString(R.string.chat_summarizing) else uiString(R.string.chat_progress_summary)
        live->uiString(R.string.chat_thinking)
        else->uiString(R.string.chat_thought_summary)
    }
    PanelExpansion(available || waiting){
        Column(Modifier.fillMaxWidth().padding(vertical=2.dp)){
            Row(Modifier.fillMaxWidth().heightIn(min=42.dp).clickable(enabled=available,role=Role.Button,
                onClickLabel=uiString(if(expanded)R.string.chat_collapse_detail else R.string.chat_expand_detail,
                    if(progress)uiString(R.string.chat_progress_summary) else uiString(R.string.chat_thought_summary))){
                expanded=!expanded
                touch?.play(if(expanded)TouchCue.Open else TouchCue.Close)
            }.semantics {
                if(available)stateDescription=uiString(R.string.chat_detail_state, if(progress)uiString(R.string.chat_progress_summary) else uiString(R.string.chat_thought_summary),
                    if(expanded)uiString(R.string.chat_expanded) else uiString(R.string.chat_collapsed))
            }.padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                val tint by animateColorAsState(if(live)lerp(muted,theme.primary,.54f) else muted,tween(230),label="思考状态")
                Glyph("effort",16,tint=tint)
                ChatSwap(label){title->Text(title,style=chatLabel(),color=tint,maxLines=1)}
                Box(Modifier.weight(1f)){
                    androidx.compose.animation.AnimatedVisibility(!expanded && available && !waiting && !settling,
                        enter=fadeIn(tween(170))+slideInVertically(tween(235)){it/2},exit=fadeOut(tween(100))){
                        val tail=remember(text){text.trimEnd().substringAfterLast('\n').trim().trim('*').trim()}
                        Text(tail,style=chatLabel().copy(fontWeight=FontWeight.Normal),color=muted,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
                AnimatedVisibility(available){
                    Box(Modifier.graphicsLayer {rotationZ=arrow.value}){
                        Glyph("down",15,tint=muted)
                    }
                }
            }
            AnimatedContent(if(expanded && available)2 else if(preview)1 else 0,
                modifier=Modifier.fillMaxWidth(),contentAlignment=Alignment.TopStart,
                transitionSpec={
                    (fadeIn(tween(175,35))+slideInVertically(tween(255)){it/4}) togetherWith
                        (fadeOut(tween(130))+slideOutVertically(tween(195)){-it/4}) using
                        SizeTransform(clip=true){_,_->tween(275,easing=FastOutSlowInEasing)}
                },label="思考过程视窗"){mode->
                when(mode){
                    1->ThoughtPreview(text,muted)
                    2->{
                        val scroll=rememberScrollState()
                        SelectionContainer {
                            Text(text,Modifier.fillMaxWidth().padding(start=30.dp,end=10.dp,bottom=10.dp)
                                .heightIn(max=224.dp).verticalScroll(scroll),
                                style=chatBody().copy(fontSize=13.sp,lineHeight=20.sp),color=muted)
                        }
                    }
                    else->Spacer(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** A short fixed viewport keeps the message list stable. One frame loop follows
 * the latest measured end, even when new tokens arrive faster than the tween. */
@Composable private fun ThoughtPreview(text:String,ink:Color){
    val density=LocalDensity.current
    val line=with(density){19.sp.toDp()}
    val scroll=rememberScrollState()
    val initialLength=remember {text.length}
    val window=remember(text){
        // Bound paragraph shaping while streaming. Keep a generous lead above
        // the three visible lines so line wrapping stays stable at the tail.
        val start=((text.length-1152).coerceAtLeast(0)/384)*384
        if(start==0)text else text.substring(if(text[start].isLowSurrogate())start+1 else start)
    }
    LaunchedEffect(scroll,density){
        val row=with(density){line.toPx()}
        var initial=true
        snapshotFlow {scroll.maxValue}.collect {end->
            if(end==Int.MAX_VALUE || end<=scroll.value)return@collect
            if(initial && initialLength>220)scroll.dispatchRawDelta((end-row*3).coerceAtLeast(0f))
            initial=false
            var last=0L
            while(scroll.value<scroll.maxValue){
                val now=withFrameNanos {it}
                val dt=if(last==0L)16f else ((now-last)/1_000_000f).coerceIn(1f,46f)
                last=now
                val remaining=(scroll.maxValue-scroll.value).toFloat()
                if(remaining<=0f)break
                val step=maxOf(row*dt/105f,remaining*(1f-kotlin.math.exp(-dt/65f)))
                if(scroll.dispatchRawDelta(minOf(remaining,step))<=0f)break
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(start=30.dp,end=10.dp,bottom=8.dp)
        .height(line*3+4.dp).graphicsLayer {compositingStrategy=CompositingStrategy.Offscreen}
        .drawWithCache {
            val edge=Brush.verticalGradient(0f to Color.Transparent,.16f to Color.White.copy(alpha=.76f),
                .55f to Color.White,.955f to Color.White,1f to Color.Transparent)
            onDrawWithContent {drawContent();drawRect(edge,blendMode=BlendMode.DstIn)}
        },contentAlignment=Alignment.BottomStart){
        Text(window,Modifier.fillMaxSize().verticalScroll(scroll,enabled=false).padding(vertical=2.dp),
            style=chatLabel().copy(fontSize=12.sp,lineHeight=19.sp,fontWeight=FontWeight.Normal),color=ink)
    }
}
