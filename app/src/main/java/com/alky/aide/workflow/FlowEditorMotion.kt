package com.alky.aide

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme

// Each sibling list has its own geometry. Leave the actual order untouched
// until drop so a lifted block keeps pointer capture, even with expanded children.
internal class StepMotion(val count:Int,private val touch:InteractionHaptics?){
    val heights=IntArray(count)
    var bounds:LayoutCoordinates?=null
    var active by mutableIntStateOf(-1)
    var target by mutableIntStateOf(-1)
    var distance by mutableFloatStateOf(0f)
    var velocity=0f
    var settling=false

    fun lift(index:Int):Boolean {
        if(active>=0)return false
        active=index
        target=index
        touch?.play(TouchCue.Open)
        return true
    }

    fun move(delta:Float){
        if(active<0 || settling)return
        distance+=delta
        var remaining=distance
        var slot=active
        // Measure only in the direction of travel. The next neighbour may
        // contain a tall nested loop while the lifted row is a single line.
        if(remaining>0){
            while(slot+1<count && remaining>heights[slot+1]/2f)remaining-=heights[++slot]
        }else{
            while(slot>0 && remaining< -heights[slot-1]/2f)remaining+=heights[--slot]
        }
        if(target!=slot)touch?.play(TouchCue.Detent)
        target=slot
    }

    fun shift(index:Int):Float=when {
        index>active && index<=target -> -heights[active].toFloat()
        index<active && index>=target -> heights[active].toFloat()
        else -> 0f
    }

    suspend fun release(cancelled:Boolean,commit:(Int,Int)->Unit){
        if(active<0 || settling)return
        settling=true
        velocity=0f
        if(cancelled)target=active
        val destination=if(active<=target)(active+1..target).sumOf {heights[it]}
            else -(target until active).sumOf {heights[it]}
        try{
            animate(distance,destination.toFloat(),animationSpec=tween(175)){v,_->distance=v}
            if(active!=target)commit(active,target)
            touch?.play(TouchCue.Close)
        }finally{
            distance=0f
            target=-1
            active=-1
            settling=false
        }
    }
}

@Composable internal fun StepScroll(motion:StepMotion,scroll:ScrollState?){
    if(scroll==null || motion.active<0)return
    LaunchedEffect(scroll,motion){
        var last=withFrameNanos {it}
        while(motion.active>=0 && !motion.settling){
            val now=withFrameNanos {it}
            val delta=motion.velocity*((now-last).coerceAtMost(40_000_000L)/1_000_000_000f)
            if(delta!=0f)motion.move(scroll.scrollBy(delta))
            last=now
        }
    }
}

@Composable internal fun Modifier.stepOffset(motion:StepMotion,index:Int):Modifier {
    val lifted=motion.active==index
    val displacement=remember(motion){Animatable(0f)}
    val target=motion.shift(index)
    LaunchedEffect(motion,target){if(target!=displacement.value)displacement.animateTo(target,tween(155))}
    val scale by animateFloatAsState(if(lifted).98f else 1f,panelSpring(),label="卡片提起")
    return this.onSizeChanged {motion.heights[index]=it.height}.zIndex(if(lifted)1f else 0f)
        .graphicsLayer {
            translationY=if(lifted)motion.distance else displacement.value
            transformOrigin=TransformOrigin(.5f,0f)
            scaleX=scale
            scaleY=scale
        }
}

@Composable internal fun StepGrip(motion:StepMotion,index:Int,move:(Int,Int)->Unit){
    val colors=MiuixTheme.colorScheme
    val tint=if(motion.active==index)colors.primary else colors.onSurfaceVariantSummary.copy(alpha=.65f)
    val scope=rememberCoroutineScope()
    val latest by rememberUpdatedState(move)
    var grip by remember {mutableStateOf<LayoutCoordinates?>(null)}
    val zone=with(LocalDensity.current){58.dp.toPx()}
    val limit by rememberUpdatedState(LocalWindowInfo.current.containerSize.height-with(LocalDensity.current){LocalDockInset.current.toPx()})
    Canvas(Modifier.size(38.dp,48.dp).onGloballyPositioned {grip=it}.semantics {
        contentDescription=uiString(R.string.work_drag_to_reorder_card, index+1)
        customActions=buildList {
            if(index>0)add(CustomAccessibilityAction(uiString(R.string.work_move_up)){move(index,index-1);true})
            if(index+1<motion.count)add(CustomAccessibilityAction(uiString(R.string.work_move_down)){move(index,index+1);true})
        }
    }.pointerInput(motion,index,zone){
        var held=false
        fun release(cancelled:Boolean){
            if(held)scope.launch {motion.release(cancelled){from,to->latest(from,to)}}
            held=false
        }
        detectDragGestures(
            onDragStart={held=motion.lift(index)},
            onDragCancel={release(true)},onDragEnd={release(false)}
        ){change,amount->
            if(held){
                change.consume()
                motion.move(amount.y)
                val handle=grip
                val parent=motion.bounds
                if(handle!=null && handle.isAttached && parent!=null && parent.isAttached){
                    val y=handle.localToWindow(change.position).y
                    val rect=parent.boundsInWindow()
                    val top=if(motion.target==0)0f else ((rect.top+zone-y)/zone).coerceIn(0f,1f)
                    val bottom=if(motion.target==motion.count-1)0f else ((y-minOf(limit,rect.bottom)+zone)/zone).coerceIn(0f,1f)
                    motion.velocity=(bottom-top)*zone*9
                }
            }
        }
    }){
        val gap=5.dp.toPx()
        for(row in -1..1)for(column in 0..1)drawCircle(tint,1.35.dp.toPx(),center+Offset((column-.5f)*gap,row*gap))
    }
}
