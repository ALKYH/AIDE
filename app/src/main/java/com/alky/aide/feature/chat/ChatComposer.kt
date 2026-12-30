package com.alky.aide

import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.animation.Animatable as ColorAnimatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.*

internal enum class ChatSignal(val description:String,val tint:Color){
    Idle("",Color.Transparent),
    Running("运行中",Color(0xff55c59a)),
    Failed("本轮执行失败",Color(0xffea8290)),
    Done("已完成",Color(0xff75a6ec))
}

private val ComposerGap=10.dp
internal val ComposerRadius=26.dp
internal val ComposerShape=RoundedCornerShape(ComposerRadius)

// Sample only the sibling list, never the dock's layer which also contains this input.
@Composable internal fun ColumnScope.ChatStack(
    capture:Boolean,history:@Composable (Modifier,Dp,GraphicsLayer?)->Unit,composer:@Composable (GraphicsLayer?,()->Offset)->Unit
){
    val layer=if(capture && Build.VERSION.SDK_INT>=31 && LocalView.current.isHardwareAccelerated)rememberGraphicsLayer() else null
    var origin by remember {mutableStateOf(Offset.Zero)}
    // Measure the composer before composing the list, but paint it last so
    // its backdrop samples the current frame. No provisional zero-height inset.
    val workspace=LocalWorkspaceMotion.current
    val motion=LocalTimeline.current?.data?.sendMotion
    DisposableEffect(motion){onDispose {motion?.reset()}}
    CompositionLocalProvider(LocalSendMotion provides motion){
        SubcomposeLayout(Modifier.fillMaxWidth().weight(1f)){bounds->
            val field=subcompose("composer"){
                Column(Modifier.fillMaxWidth()){composer(layer){origin}}
            }.single().measure(bounds.copy(minHeight=0))
            val inset=field.height.toDp()+ComposerGap
            val timeline=subcompose("history"){
                val sample=if(layer==null)Modifier else Modifier.onGloballyPositioned {origin=it.positionOnScreen()}
                // The field keeps its real size and glass sample. Only the
                // history fades through the handoff, on the existing clock.
                val fade=if(!capture || workspace==null)Modifier else Modifier.graphicsLayer {
                    if(workspace.active && workspace.fromDevice!=workspace.toDevice){
                        val t=workspace.fraction.value
                        compositingStrategy=CompositingStrategy.ModulateAlpha
                        alpha=if(workspace.arrived)t.part(.26f,.55f).ease()
                            else 1f-t.part(.12f,.32f).ease()
                    }
                }
                Box(Modifier.fillMaxSize().then(sample).then(fade)){
                    if(!capture || workspace?.mounting!=true)history(Modifier.fillMaxSize(),inset,layer)
                }
            }.single().measure(bounds)
            val outgoing=if(motion==null)null else subcompose("outgoing"){
                Box(Modifier.fillMaxSize()){SendOverlay(motion)}
            }.single().measure(bounds)
            layout(timeline.width,timeline.height){
                timeline.placeRelative(0,0)
                field.placeRelative(0,timeline.height-field.height)
                outgoing?.placeRelative(0,0)
            }
        }
    }
}

@Composable internal fun ComposerSurface(signal:ChatSignal,layer:GraphicsLayer?,origin:()->Offset,
    modifier:Modifier=Modifier,folded:Boolean=false,body:@Composable ()->Unit){
    val colors=MaterialTheme.colorScheme
    val light=colors.surface.luminance()>.5f
    val display=LocalDisplay.current
    val glass=display.style==VisualStyle.GLASS
    val radius=if(folded)32.dp else ComposerRadius
    val animatedRadius by animateDpAsState(radius,panelSpring(),label="输入框圆角")
    val shape=RoundedCornerShape(animatedRadius)
    val density=LocalDensity.current.density
    val level=display.glassLevel
    val surface=lerp(colors.surface,if(light)Color.White else colors.surfaceContainerHigh,.55f)
    val coating=animateFloatAsState(when{
        layer==null->.93f
        !glass->.83f
        light->.71f-.09f*level
        else->.77f-.08f*level
    },tween(185),label="输入框玻璃浓度")
    val rim=remember(light,colors,glass){
        val shine=Color.White.copy(alpha=if(light).95f else .36f)
        val outline=colors.outline.copy(alpha=if(glass).19f else .1f)
        Brush.linearGradient(if(glass)listOf(shine,lerp(shine,Color(0xff92defb),.44f).copy(alpha=if(light).52f else .21f),
            outline,lerp(shine,Color(0xffffc9ae),.38f).copy(alpha=if(light).49f else .18f),shine.copy(alpha=.27f))
            else listOf(shine,outline,shine.copy(alpha=.28f)))
    }
    Box(modifier.fillMaxWidth().composerMotion().shadow(if(glass)4.dp else 2.dp,shape,clip=false)
        .clip(shape).border(1.dp,rim,shape)
        // Empty padding belongs to the composer, never the links scrolling behind it.
        .pointerInput(Unit){awaitPointerEventScope {while(true)awaitPointerEvent()}}
        .semantics {if(signal!=ChatSignal.Idle)stateDescription=chatLabel(signal.description)}){
        // Composite the filtered sibling over a clean base. Transparent pixels of
        // the sample must not expose the original sharp text or the inner shadow.
        Spacer(Modifier.matchParentSize().background(colors.surface))
        if(layer!=null){
            val stationary=LocalStaticRenderEffects.current
            val optics=remember(light,level,density,radius,glass,stationary){
                BackdropOptics(light,level,density/3f,false,radius.value,stationary=stationary)
            }
            if(glass)Box(Modifier.matchParentSize()){DockBackdrop(layer,optics,origin,reduction=3)}
            else {
                var here by remember {mutableStateOf(Offset.Zero)}
                Spacer(Modifier.matchParentSize().onGloballyPositioned {here=it.positionOnScreen()}
                    .blur(16.dp).drawBehind {
                        val delta=origin()-here
                        translate(delta.x,delta.y){drawLayer(layer)}
                    })
            }
        }
        Spacer(Modifier.matchParentSize().drawBehind {drawRect(surface,alpha=coating.value)})
        FlowLight(signal,Modifier.matchParentSize(),light)
        body()
    }
}

private const val flowPeriod=59_000
private const val flowTail=21_000

// Preserve the current position, hue and intensity across interruptions. The
// infinite animation only runs during execution, and the tail eventually rests.
@Composable private fun FlowLight(signal:ChatSignal,modifier:Modifier,light:Boolean){
    val phase=remember {Animatable(0f)}
    val strength=remember {Animatable(0f)}
    val tint=remember {ColorAnimatable(signal.tint)}
    LaunchedEffect(signal){
        if(signal==ChatSignal.Idle)return@LaunchedEffect
        if(tint.value.alpha==0f)tint.snapTo(signal.tint)
        else tint.animateTo(signal.tint,tween(760,easing=FastOutSlowInEasing))
    }
    LaunchedEffect(signal){
        if(signal==ChatSignal.Idle){
            strength.animateTo(0f,tween(540))
        }else{
            strength.animateTo(1f,tween(420))
            if(signal!=ChatSignal.Running)strength.animateTo(.18f,tween(flowTail,easing=FastOutSlowInEasing))
        }
    }
    LaunchedEffect(signal){
        when(signal){
            ChatSignal.Running->{
                phase.snapTo(phase.value%1f)
                phase.animateTo(phase.value+1f,infiniteRepeatable(tween(flowPeriod,easing=LinearEasing)))
            }
            ChatSignal.Idle->Unit
            else->phase.animateTo(phase.value+.36f,tween(flowTail,easing=FastOutSlowInEasing))
        }
    }
    val lit by remember {derivedStateOf {strength.value>0f}}
    if(!lit)return
    val hardware=LocalView.current.isHardwareAccelerated
    if(Build.VERSION.SDK_INT>=33 && hardware){
        val paint=remember {runCatching {
            android.graphics.Paint().apply {isDither=true;shader=android.graphics.RuntimeShader(flowShader)}
        }.getOrNull()}
        if(paint!=null){
            Spacer(modifier.graphicsLayer().drawBehind {
                if(size.isEmpty())return@drawBehind
                val shader=paint.shader as android.graphics.RuntimeShader
                val hue=tint.value
                val t=phase.value*2f*PI.toFloat()
                shader.setFloatUniform("extent",size.width,size.height)
                shader.setFloatUniform("tint",hue.red,hue.green,hue.blue,if(light).52f else .36f)
                shader.setFloatUniform("opacity",(if(light).45f else .48f)*strength.value)
                shader.setFloatUniform("a",.47f+.43f*sin(t+.52f*sin(2*t)),.86f-.1f*cos(2*t))
                shader.setFloatUniform("b",.52f+.5f*cos(t-.4f*cos(3*t)),.14f+.11f*sin(2*t))
                shader.setFloatUniform("c",.48f-.58f*sin(t+.85f),.54f+.42f*cos(t))
                drawIntoCanvas {it.nativeCanvas.drawRect(0f,0f,size.width,size.height,paint)}
            })
            return
        }
    }
    Spacer(modifier.graphicsLayer().drawWithCache {
        // Only rebuild the shader when tint or size changes, never on motion.
        val hue=tint.value
        val stops=Array(65){i->
            val x=i/64f
            val core=exp(-30f*x*x)
            val color=lerp(hue,Color.White,core*if(light).52f else .36f)
            x to color.copy(alpha=if(i==64)0f else exp(-5.4f*x*x))
        }
        val radius=(size.width*.68f).coerceAtLeast(1f)
        val field=Brush.radialGradient(*stops,center=Offset.Zero,radius=radius)
        onDrawBehind {
            val t=phase.value*2f*PI.toFloat()
            val opacity=(if(light).45f else .48f)*strength.value
            fun pool(x:Float,y:Float,amount:Float){
                translate(x*size.width,y*size.height){
                    scale(1f,(size.height*1.36f/radius).coerceIn(.35f,1.2f),Offset.Zero){
                        drawRect(field,Offset(-radius,-radius),Size(radius*2,radius*2),alpha=amount*opacity)
                    }
                }
            }
            pool(.47f+.43f*sin(t+.52f*sin(2*t)),.86f-.1f*cos(2*t),1f)
            pool(.52f+.5f*cos(t-.4f*cos(3*t)),.14f+.11f*sin(2*t),.63f)
            pool(.48f-.58f*sin(t+.85f),.54f+.42f*cos(t),.46f)
        }
    })
}

@Composable internal fun ContextRing(usage:ContextUsage?,hint:Boolean=true,content:@Composable ()->Unit){
    val fraction=usage?.fraction
    val amount=animateFloatAsState(fraction ?: 0f,tween(440),label="上下文用量")
    val colors=MaterialTheme.colorScheme
    val ink=androidx.compose.animation.animateColorAsState(when{
        fraction==null->colors.outline
        fraction>=.9f->colors.error
        fraction>=.75f->if(colors.surface.luminance()>.5f)Color(0xffac6709) else Color(0xffffc172)
        else->colors.primary
    },tween(300),label="上下文用量颜色")
    val info=when{
        usage==null->uiString(R.string.chat_no_tokens)
        fraction==null->uiString(R.string.chat_context_unknown, usage.label)
        else->uiString(R.string.chat_used_context, (fraction*100).roundToInt(), usage.label)
    }
    Box(Modifier.size(56.dp).semantics {
        stateDescription=info
        if(fraction!=null)progressBarRangeInfo=ProgressBarRangeInfo(fraction,0f..1f)
    }.drawBehind {
        val stroke=2.4.dp.toPx()
        val r=(size.minDimension-stroke)/2
        drawCircle(ink.value.copy(alpha=.18f),r,style=Stroke(stroke))
        if(amount.value>0f)drawArc(ink.value,-90f,360f*amount.value,false,
            topLeft=Offset(stroke/2,stroke/2),size=Size(2*r,2*r),style=Stroke(stroke,cap=StrokeCap.Round))
    },contentAlignment=Alignment.Center){
        IconHint(info,hint && usage!=null,content)
    }
}

// Evaluate the three Gaussian fields at display resolution, with no tiled
// blur texture. A fixed subpixel dither avoids bands without temporal shimmer.
internal const val flowShader="""
uniform float2 extent, a, b, c;
uniform float4 tint;
uniform float opacity;
float4 pool(float2 delta, float weight) {
    float2 v = delta / float2(0.68, 1.36);
    float r = dot(v,v);
    float alpha = weight * opacity * exp(-5.4*r);
    float3 rgb = mix(tint.rgb,float3(1.0),tint.a*exp(-30.0*r));
    return float4(rgb*alpha,alpha);
}
half4 main(float2 pos) {
    float2 uv = pos/extent;
    float4 x = pool(uv-a,1.0);
    float4 y = pool(uv-b,0.63);
    float4 z = pool(uv-c,0.46);
    float4 outColor = z+(1.0-z.a)*(y+(1.0-y.a)*x);
    float noise = fract(52.982*fract(dot(pos,float2(0.06711056,0.00583715))))-0.5;
    outColor.rgb = clamp(outColor.rgb+noise*min(outColor.a,0.00392),0.0,outColor.a);
    return half4(outColor);
}
"""
