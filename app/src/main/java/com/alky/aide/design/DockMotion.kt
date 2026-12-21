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
