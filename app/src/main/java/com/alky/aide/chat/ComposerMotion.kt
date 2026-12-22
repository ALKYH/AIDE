package com.alky.aide

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.roundToInt

// Only direct vertical scrolling of the timeline changes the composer. In
// particular, reveal, scroll-to-end and tool log scrolling must not toggle it.
@Composable internal fun Modifier.observeComposerScroll(list:LazyListState,onFold:((Boolean)->Unit)?):Modifier {
    if(onFold==null)return this
    val fold by rememberUpdatedState(onFold)
    val threshold=with(LocalDensity.current){14.dp.toPx()}
    val observer=remember(list,threshold){
        object:NestedScrollConnection{
            var travel=0f
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
                if(source!=NestedScrollSource.UserInput || !list.isScrollInProgress)return Offset.Zero
                val dy=if(consumed.y==0f && (list.canScrollBackward || list.canScrollForward))available.y else consumed.y
                if(dy*travel<0f)travel=0f
                travel+=dy
                if(abs(travel)>=threshold){
                    fold(travel>0f)
                    travel=0f
                }
                return Offset.Zero
            }
            override suspend fun onPreFling(available:Velocity):Velocity{
                travel=0f
                return Velocity.Zero
            }
        }
    }
    return nestedScroll(observer)
}

// The editor and right-hand controls stay mounted at every point of the
// transition. The clipping window moves, without rewrapping the draft.
@Composable internal fun FoldingComposer(folded:Boolean,input:String,expand:()->Unit,
    extras:@Composable ColumnScope.()->Unit, field:@Composable (Modifier)->Unit,
    tools:@Composable RowScope.()->Unit, submit:@Composable RowScope.()->Unit){
    val progress=animateFloatAsState(if(folded)1f else 0f,panelSpring(),label="输入框收起")
    val compact by remember {derivedStateOf {progress.value>.5f}}
    val draftOpacity=queueDraftOpacity()
    val line=chatBody().lineHeight
    val open by rememberUpdatedState(expand)
    val hidden=if(folded)Modifier.blockExitingPanel() else Modifier
    Layout(modifier=Modifier.fillMaxWidth().padding(start=11.dp),content={
        Column(hidden.fillMaxWidth(),content=extras)
        Box(Modifier.clipToBounds().layout {measurable,bounds->
            val child=measurable.measure(bounds.copy(minWidth=bounds.maxWidth))
            val p=progress.value.coerceIn(0f,1f)
            val height=lerp(child.height,minOf(child.height,line.roundToPx()),p)
            layout(bounds.minWidth,height){child.placeRelative(0,-(10.dp.toPx()*p).roundToInt())}
        }){
            field(Modifier.fillMaxWidth().onFocusChanged {if(it.isFocused)open()}
                .pointerInput(Unit){awaitEachGesture {
                    awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                    open()
                }}.padding(horizontal=7.dp,vertical=10.dp))
        }
        Row(hidden,verticalAlignment=Alignment.CenterVertically,content=tools)
        Row(verticalAlignment=Alignment.CenterVertically,content=submit)
        if(input.isNotEmpty() && (folded || compact)){
            Text(remember(input){input.replace('\n',' ')},
                Modifier.clearAndSetSemantics {}.padding(horizontal=7.dp),
                style=chatBody(),color=MaterialTheme.colorScheme.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }){children,limits->
        val p=progress.value.coerceIn(0f,1f)
        val width=(limits.maxWidth-lerp(11.dp.roundToPx(),4.dp.roundToPx(),p)).coerceAtLeast(0)
        val loose=limits.copy(minWidth=0,minHeight=0)
        val end=children[3].measure(loose)
        val left=(width-end.width).coerceAtLeast(0)
        val toolbar=children[2].measure(loose.copy(minWidth=left,maxWidth=left))
        val header=children[0].measure(loose)
        val compactWidth=(left-4.dp.roundToPx()).coerceAtLeast(0)
        val preview=children.getOrNull(4)?.measure(loose.copy(maxWidth=compactWidth))
        val fieldWidth=lerp(width,compactWidth,(p*1.6f).coerceAtMost(1f))
        val text=children[1].measure(loose.copy(minWidth=fieldWidth,maxWidth=fieldWidth))
        val pad=lerp(8.dp.roundToPx(),4.dp.roundToPx(),p)
        val row=maxOf(end.height,toolbar.height)
        val active=maxOf(text.height,end.height)
        val body=lerp(header.height+text.height+row,active,p)
        val height=limits.constrainHeight(body+pad*2)
        val reveal=(1f-p*1.7f).coerceIn(0f,1f)
        layout(limits.maxWidth,height){
            if(reveal>0f){
                header.placeRelativeWithLayer(0,pad-(header.height*p).roundToInt()){alpha=reveal}
                toolbar.placeRelativeWithLayer(0,height-pad-(row+toolbar.height)/2){
                    alpha=reveal
                    translationY=(1f-reveal)*12.dp.toPx()
                    scaleX=.92f+.08f*reveal
                    scaleY=scaleX
                }
            }
            val blend=if(preview==null)0f else ((p-.65f)/.35f).coerceIn(0f,1f)
            text.placeRelativeWithLayer(0,pad+lerp(header.height,(active-text.height)/2,p)){alpha=1f-blend}
            if(preview!=null && blend>0f){
                preview.placeRelativeWithLayer(0,(height-preview.height)/2){alpha=blend*draftOpacity.value}
            }
            end.placeRelative(left,height-pad-lerp((row+end.height)/2,(active+end.height)/2,p))
        }
    }
}
