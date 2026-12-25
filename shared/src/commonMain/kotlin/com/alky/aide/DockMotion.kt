package com.alky.aide

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import top.yukonga.miuix.kmp.anim.folmeSpring
import kotlin.math.*

data class StudioDestination(val tab: Int, val label: String, val icon: String)
val destinations = listOf(StudioDestination(1,"工作区","code"), StudioDestination(2,"产出","release"),
    StudioDestination(0,"对话","chat"), StudioDestination(3,"设置","settings"))

class DockMotion(val position:State<Float>,val bend:State<Float>,val held:State<Float>,val contact:State<Float>,val rtl:Boolean,
    private val slotScale:State<Float>?=null){
    val widthRatio get()=slotScale?.value ?: 1f
    val stretchX get()=(1f+abs(bend.value)*.22f+held.value*.055f)*widthRatio
    val stretchY get()=1f-abs(bend.value)*.13f-held.value*.035f
    fun left(width:Float,cell:Float)=if(rtl)width-cell*(1f+position.value) else cell*position.value
    fun layer(modifier:Modifier,cell:androidx.compose.ui.unit.Dp)=modifier
        .graphicsLayer {
            translationX=cell.toPx()*position.value*(if(rtl)-1f else 1f)
            scaleX=stretchX
            scaleY=stretchY
        }
}

@Composable fun rememberDockMotion(selected:Int,count:Int,inset:Dp=0.dp,pick:(Int)->Unit):Pair<DockMotion,Modifier>{
    val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
    val position=remember(count,rtl){mutableFloatStateOf(selected.toFloat())}
    val contact=remember {mutableFloatStateOf(0f)}
    var impulse by remember {mutableFloatStateOf(0f)}
    var dragging by remember(position){mutableStateOf(false)}
    var release by remember(position){mutableIntStateOf(0)}
    val destination by rememberUpdatedState(selected)
    // The bar hosts the whole page. Keep press, release and spring updates
    // out of that composition. Re-grabbing cancels settling immediately.
    val pressure=remember(position){Animatable(0f)}
    LaunchedEffect(position){
        snapshotFlow {dragging}.collect {pressed->
            val target=if(pressed)1f else 0f
            if(pressure.targetValue!=target)launch(start=CoroutineStart.UNDISPATCHED){pressure.animateTo(target,folmeSpring(damping=.9f,response=.38f))}
        }
    }
    LaunchedEffect(position){
        snapshotFlow {if(dragging)null else destination to release}.collectLatest {rest->
            val target=rest?.first?.toFloat() ?: return@collectLatest
            if(position.floatValue!=target){
                animate(position.floatValue,target,animationSpec=folmeSpring(damping=.9f,response=.38f)){
                    value,_->if(!dragging)position.floatValue=value
                }
            }
        }
    }
    val bendMotion=remember(position){Animatable(0f)}
    LaunchedEffect(bendMotion){
        snapshotFlow {
            val intent=if(dragging)impulse else (destination-position.floatValue).coerceIn(-1f,1f)
            // Tiny velocity fluctuations should not restart a spring on
            // every pointer sample. Position and the spring remain continuous.
            ((if(rtl)-intent else intent)*32f).roundToInt()
        }.collect {step->
            val target=step/32f
            if(bendMotion.targetValue!=target)launch(start=CoroutineStart.UNDISPATCHED){
                bendMotion.animateTo(target,spring(dampingRatio=.82f,stiffness=500f))
            }
        }
    }
    val bend=bendMotion.asState()
    val held=pressure.asState()
    val motion=remember(position,bend,held,rtl){DockMotion(position,bend,held,contact,rtl)}
    val choose by rememberUpdatedState(pick)
    val gesture=Modifier.pointerInput(count,rtl,inset){
        awaitEachGesture {
            val down=awaitFirstDown(pass=PointerEventPass.Initial)
            val margin=inset.roundToPx()
            val cell=(size.width-2f*margin)/count
            if(cell<=0f)return@awaitEachGesture
            fun logical(x:Float)=((if(rtl)size.width-x else x)-margin)/cell-.5f
            val start=logical(down.position.x)
            // A quick second drag may interrupt a settling lens. Anchor to
            // the selected tab, never to the lens crossing another button.
            val grabOffset=(destination-start).takeIf {abs(it)<=.5f} ?: 0f
            var previousX=down.position.x
            var previousTime=down.uptimeMillis
            fun move(x:Float,time:Long){
                val dx=logical(x)-logical(previousX)
                val speed=dx*1000f/(time-previousTime).coerceAtLeast(1L)
                if(abs(dx)>.001f)impulse=sign(dx)*(.20f+abs(speed)*.12f).coerceAtMost(1f)
                dragging=true
                val follow=(abs(x-down.position.x)/cell).coerceAtMost(1f)
                position.floatValue=(logical(x)+grabOffset*(1f-follow)).coerceIn(0f,(count-1).toFloat())
                previousX=x;previousTime=time
            }
            fun contactAt(y:Float){contact.floatValue=((y/size.height.coerceAtLeast(1)) * 2f-1f).coerceIn(-1f,1f)}
            try{
                val slop=viewConfiguration.touchSlop
                while(true){
                    val event=awaitPointerEvent(PointerEventPass.Initial)
                    val change=event.changes.singleOrNull()
                    if(change==null || change.id!=down.id || change.isConsumed){
                        event.changes.forEach {it.consume()}
                        break
                    }
                    val point=change.position
                    val dx=abs(point.x-down.position.x)
                    val dy=abs(point.y-down.position.y)
                    // Let selectable handle taps, keyboard and accessibility.
                    // Reject a vertical gesture before it can trigger a click.
                    if(!dragging && max(dx,dy)<=slop){
                        if(!change.pressed)break
                        continue
                    }
                    change.consume()
                    if(!dragging && dx<dy*1.25f)break
                    if(point.y !in -slop*2..size.height+slop*2 ||
                        point.x !in -slop*2..size.width+slop*2)break
                    contactAt(point.y)
                    move(point.x,change.uptimeMillis)
                    if(!change.pressed){
                        val target=position.floatValue.roundToInt().coerceIn(0,count-1)
                        if(target!=destination)choose(target)
                        break
                    }
                }
            }finally{
                if(dragging)release++
                dragging=false
                impulse=0f
            }
        }
    }
    return motion to gesture
}
