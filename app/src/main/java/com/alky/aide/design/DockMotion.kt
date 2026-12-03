package com.alky.aide

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.*

internal class DockMotion(val position:State<Float>,val bend:State<Float>,val held:State<Float>,val contact:State<Float>,val rtl:Boolean){
    val stretchX get()=1f+abs(bend.value)*.22f+held.value*.055f
    val stretchY get()=1f-abs(bend.value)*.13f-held.value*.035f
    fun left(width:Float,cell:Float)=if(rtl)width-cell*(1f+position.value) else cell*position.value
    fun layer(modifier:Modifier,cell:androidx.compose.ui.unit.Dp)=modifier
        .offset {androidx.compose.ui.unit.IntOffset((cell.toPx()*position.value).roundToInt(),0)}
        .graphicsLayer {scaleX=stretchX;scaleY=stretchY}
}

@Composable internal fun rememberDockMotion(selected:Int,count:Int,pick:(Int)->Unit):Pair<DockMotion,Modifier>{
    var drag by remember(count){mutableStateOf<Float?>(null)}
    var pressedLens by remember {mutableStateOf(false)}
    val contact=remember {mutableFloatStateOf(0f)}
    var impulse by remember {mutableFloatStateOf(0f)}
    val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
    val position=animateFloatAsState(drag ?: selected.toFloat(),if(drag!=null)snap() else panelSpring(),label="透镜位置")
    val target by remember(selected,position,rtl){derivedStateOf {
        ((if(drag!=null)impulse else (selected-position.value).coerceIn(-1f,1f))*if(rtl)-1f else 1f)
    }}
    val bend=animateFloatAsState(target,spring(dampingRatio=.82f,stiffness=500f),label="玻璃形变")
    val held=animateFloatAsState(if(pressedLens || drag!=null)1f else 0f,panelSpring(),label="透镜按压")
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

// Record the icon row once. The lens replays only its footprint and leaves the rest sharp.
@Composable internal fun Modifier.recordDockIcons(layer:GraphicsLayer?,motion:DockMotion,count:Int):Modifier{
    if(layer==null)return this
    val outline=remember {Path()}
    return drawWithContent {
        val cell=size.width/count
        val cx=motion.left(size.width,cell)+cell/2
        val cy=size.height/2
        val halfWidth=cell*motion.stretchX/2
        val halfHeight=cy*motion.stretchY
        val radius=minOf(cell,size.height)/2
        outline.reset()
        outline.addRoundRect(RoundRect(Rect(cx-halfWidth,cy-halfHeight,cx+halfWidth,cy+halfHeight),
            CornerRadius(radius*motion.stretchX,radius*motion.stretchY)))
        clipPath(outline,ClipOp.Difference){this@drawWithContent.drawContent()}
    }.graphicsLayer().drawWithContent {
        // Keep motion reads outside this recording layer. Text, icons and ripples invalidate it independently.
        layer.record {this@drawWithContent.drawContent()}
        drawLayer(layer)
    }
}

@Composable internal fun Modifier.refractDockIcons(layer:GraphicsLayer,motion:DockMotion,count:Int,level:Int):Modifier{
    val shader=if(Build.VERSION.SDK_INT>=33)remember {RuntimeShader(iconLensShader)} else null
    // The shader and the small set of native effects are reused across gestures.
    val effects=remember(shader,level){mutableMapOf<Triple<Int,Int,Int>,RenderEffect>()}
    return graphicsLayer {
        if(Build.VERSION.SDK_INT>=33 && shader!=null && size.width>0f && size.height>0f){
            val step=(motion.bend.value*8f).roundToInt()
            val key=Triple(size.width.roundToInt(),size.height.roundToInt(),step)
            renderEffect=effects.getOrPut(key){
                if(effects.size>=40)effects.clear()
                shader.setFloatUniform("extent",size.width,size.height)
                shader.setFloatUniform("travel",step/8f)
                shader.setFloatUniform("power",(.6f+level*.26f)*density)
                android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"icons").asComposeRenderEffect()
            }
        }
    }.drawWithContent {
        val x=motion.left(size.width*count,size.width)
        translate(-x,0f){drawLayer(layer)}
    }
}

private const val iconLensShader="""
uniform shader icons;
uniform float2 extent;
uniform float travel;
uniform float power;
half4 main(float2 p){
    float2 q=p-extent*.5;
    float r=min(extent.x,extent.y)*.5;
    float2 normal=q-float2(clamp(q.x,-(extent.x*.5-r),extent.x*.5-r),0.);
    float edge=smoothstep(.40,1.,length(normal)/max(r,1.));
    float2 n=normal/max(length(normal),1.);
    float2 shift=(n*(.65+abs(travel)*2.)+float2(travel,0.))*edge*power;
    return icons.eval(p-shift);
}
"""
