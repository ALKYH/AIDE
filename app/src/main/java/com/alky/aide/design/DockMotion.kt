package com.alky.aide

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.*

internal class DockMotion(val position:State<Float>,val bend:State<Float>,val held:State<Float>,val contact:State<Float>,val rtl:Boolean,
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

@Composable internal fun rememberDockMotion(selected:Int,count:Int,inset:Dp=0.dp,pick:(Int)->Unit):Pair<DockMotion,Modifier>{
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
            if(pressure.targetValue!=target)launch(start=CoroutineStart.UNDISPATCHED){pressure.animateTo(target,panelSpring())}
        }
    }
    LaunchedEffect(position){
        snapshotFlow {if(dragging)null else destination to release}.collectLatest {rest->
            val target=rest?.first?.toFloat() ?: return@collectLatest
            if(position.floatValue!=target){
                animate(position.floatValue,target,animationSpec=panelSpring()){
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

// Record the icon row once. The lens replays only its footprint and leaves the rest sharp.
@Composable internal fun Modifier.recordDockIcons(layer:GraphicsLayer?,motion:DockMotion,count:Int):Modifier{
    if(layer==null)return this
    val outline=remember {Path()}
    return drawWithContent {
        val margin=dockLensInset.roundToPx().toFloat()
        val inner=size.width-2*margin
        val cell=inner/count
        val cx=margin+motion.left(inner,cell)+cell/2
        val cy=size.height/2
        val halfWidth=cell*motion.stretchX/2
        val halfHeight=(cy-margin)*motion.stretchY
        val radius=minOf(cell,size.height-2*margin)/2
        outline.reset()
        outline.addRoundRect(RoundRect(Rect(cx-halfWidth,cy-halfHeight,cx+halfWidth,cy+halfHeight),
            CornerRadius(radius*motion.stretchX,radius*motion.stretchY)))
        clipPath(outline,ClipOp.Difference){this@drawWithContent.drawContent()}
    }.graphicsLayer().drawWithContent {
        // Keep motion reads outside this recording layer. Text and icons invalidate it independently.
        layer.record {this@drawWithContent.drawContent()}
        drawLayer(layer)
    }
}

@Composable internal fun Modifier.refractDockIcons(layer:GraphicsLayer,motion:DockMotion,count:Int,level:Int,backing:Color):Modifier{
    val effects=if(Build.VERSION.SDK_INT>=33)remember(level,backing,androidx.compose.ui.platform.LocalDensity.current.density){
        IconOptics(level,backing)
    } else null
    return graphicsLayer {
        if(Build.VERSION.SDK_INT>=33 && effects!=null){
            renderEffect=effects.effect(size,density,(motion.bend.value*8f).roundToInt().coerceIn(-8,8))
        }
    }.drawWithContent {
        val x=motion.left(size.width*count,size.width)
        val margin=dockLensInset.roundToPx().toFloat()
        // Widen the lens, not the type underneath it. The deliberate bend
        // distortion remains separate from the change in slot width.
        val ratio=motion.widthRatio
        if(ratio==1f)translate(-x-margin,-margin){drawLayer(layer)}
        else scale(1f/ratio,1f){translate(-x-margin,-margin){drawLayer(layer)}}
    }
}

// Only one footprint is live. Do not allocate a lookup key on every animation frame.
@androidx.annotation.RequiresApi(33)
private class IconOptics(val level:Int,val backing:Color){
    private val shader=RuntimeShader(iconLensShader)
    private var extent=Size.Zero
    private val effects=arrayOfNulls<RenderEffect>(17)
    fun effect(size:Size,density:Float,step:Int):RenderEffect? {
        if(size.isEmpty())return null
        if(extent!=size){
            extent=size
            effects.fill(null)
            shader.setFloatUniform("extent",size.width,size.height)
            shader.setFloatUniform("power",(.65f+level*.25f)*density)
            shader.setFloatUniform("backing",backing.red,backing.green,backing.blue)
        }
        return effects[step+8] ?: run {
            shader.setFloatUniform("travel",step/8f)
            android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"icons").asComposeRenderEffect().also {effects[step+8]=it}
        }
    }
}

private const val iconLensShader="""
uniform shader icons;
uniform float2 extent;
uniform float travel;
uniform float power;
uniform float3 backing;
half4 main(float2 p){
    float2 q=p-extent*.5;
    float r=min(extent.x,extent.y)*.5;
    float2 axis=extent*.5-r;
    float2 delta=q-clamp(q,-axis,axis);
    float d=length(delta);
    float edge=smoothstep(.54,1.,d/max(r,1.));
    if(edge<=0.)return icons.eval(p);
    float2 n=delta/max(d,1.);
    float2 focus=p-(n*(.65+abs(travel)*2.5)+float2(travel*.8,0.))*edge*edge*power;
    float2 split=n*(.24+abs(travel)*.54)*power*edge*edge;
    half4 red=icons.eval(focus-split);
    half4 mid=icons.eval(focus);
    half4 blue=icons.eval(focus+split);
    // Reconstruct premultiplied coverage, including dark glyphs over a light lens.
    half a=max(red.a,max(mid.a,blue.a));
    half3 rgb=half3(red.r,mid.g,blue.b)+half3(backing)*(a-half3(red.a,mid.a,blue.a));
    return half4(clamp(rgb,half3(0.),half3(a)),a);
}
"""
