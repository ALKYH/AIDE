package com.alky.aide

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import top.yukonga.miuix.kmp.anim.folmeSpring
import kotlin.math.*

data class StudioDestination(val tab: Int, val label: String, val icon: String)
val destinations = listOf(StudioDestination(1,"工作区","code"), StudioDestination(2,"产出","release"),
    StudioDestination(0,"对话","chat"), StudioDestination(3,"设置","settings"))

class DockMotion(val position:State<Float>,val bend:State<Float>,val held:State<Float>,val contact:State<Float>,val rtl:Boolean){
    val stretchX get()=1f+abs(bend.value)*.22f+held.value*.055f
    val stretchY get()=1f-abs(bend.value)*.13f-held.value*.035f
    fun left(width:Float,cell:Float)=if(rtl)width-cell*(1f+position.value) else cell*position.value
    fun layer(modifier:Modifier,cell:androidx.compose.ui.unit.Dp)=modifier
        .offset {androidx.compose.ui.unit.IntOffset((cell.toPx()*position.value).roundToInt(),0)}
        .graphicsLayer {scaleX=stretchX;scaleY=stretchY}
}

@Composable fun rememberDockMotion(selected:Int,count:Int,pick:(Int)->Unit):Pair<DockMotion,Modifier>{
    var drag by remember(count){mutableStateOf<Float?>(null)}
    var pressedLens by remember {mutableStateOf(false)}
    val contact=remember {mutableFloatStateOf(0f)}
    var impulse by remember {mutableFloatStateOf(0f)}
    val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
    val position=animateFloatAsState(drag ?: selected.toFloat(),if(drag!=null)snap() else folmeSpring(damping=.9f,response=.38f),label="透镜位置")
    val target by remember(selected,position,rtl){derivedStateOf {
        ((if(drag!=null)impulse else (selected-position.value).coerceIn(-1f,1f))*if(rtl)-1f else 1f)
    }}
    val bend=animateFloatAsState(target,spring(dampingRatio=.82f,stiffness=500f),label="玻璃形变")
    val held=animateFloatAsState(if(pressedLens || drag!=null)1f else 0f,folmeSpring(damping=.9f,response=.38f),label="透镜按压")
    val motion=remember(position,bend,held,rtl){DockMotion(position,bend,held,contact,rtl)}
    val choose by rememberUpdatedState(pick)
    val gesture=Modifier.pointerInput(count,rtl){
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false)
            val cell=size.width.toFloat()/count
            if(cell<=0f)return@awaitEachGesture
            fun logical(x:Float)=(if(rtl)size.width-x else x)/cell-.5f
            val start=logical(down.position.x)
            val grabOffset=(position.value-start).takeIf {abs(it)<=.5f} ?: 0f
            var previousX=down.position.x
            var previousTime=down.uptimeMillis
            fun move(x:Float,time:Long){
                val dx=logical(x)-logical(previousX)
                val speed=dx*1000f/(time-previousTime).coerceAtLeast(1L)
                if(abs(dx)>.001f)impulse=sign(dx)*(.20f+abs(speed)*.12f).coerceAtMost(1f)
                drag=(logical(x)+grabOffset).coerceIn(0f,(count-1).toFloat())
                previousX=x;previousTime=time
            }
            fun contactAt(y:Float){contact.floatValue=((y/size.height.coerceAtLeast(1)) * 2f-1f).coerceIn(-1f,1f)}
            contactAt(down.position.y)
            pressedLens=abs(position.value-start)<=.5f
            try{
                val first=awaitHorizontalTouchSlopOrCancellation(down.id){change,_->change.consume()} ?: return@awaitEachGesture
                move(first.position.x,first.uptimeMillis)
                val released=horizontalDrag(first.id){change->
                    contactAt(change.position.y);move(change.position.x,change.uptimeMillis);change.consume()
                }
                if(released)drag?.let {choose(it.roundToInt().coerceIn(0,count-1))}
            }finally{pressedLens=false;drag=null;impulse=0f}
        }
    }
    return motion to gesture
}
