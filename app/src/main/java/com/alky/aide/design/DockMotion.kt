@file:JvmName("AndroidDockEffects")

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
