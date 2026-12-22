package com.alky.aide

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// Capture after edge filtering so the glass sees exactly what is behind it.
// The inset reserves space for the final message, never for the gradient.
internal fun Modifier.chatBackdrop(scene:GraphicsLayer?):Modifier {
    if(scene==null)return this
    return drawWithContent {
        scene.record {this@drawWithContent.drawContent()}
        drawLayer(scene)
    }
}

@Composable internal fun Modifier.conversationEdges(list:LazyListState,compact:Boolean):Modifier {
    val accelerated=Build.VERSION.SDK_INT>=31 && LocalView.current.isHardwareAccelerated
    val density=LocalDensity.current
    val band=with(density){(if(compact)42.dp else 72.dp).roundToPx().coerceAtLeast(1)}
    val filters=remember(band,accelerated){
        if(accelerated && Build.VERSION.SDK_INT>=31)
            edgeEffect(band,true) to edgeEffect(band,false) else null
    }
    val surface=MaterialTheme.colorScheme.surface
    return drawWithCache {
        val bottom=size.height
        val limit=minOf(band,(bottom*.19f).roundToInt())
        // Compress the complete ramp when the keyboard reduces the viewport.
        // Cropping it would leave a faint hard line against the header.
        val stretch=limit.toFloat()/band
        val travel=minOf(limit,46.dp.roundToPx()).coerceAtLeast(1)
        fun extent(distance:Int):Int {
            val t=(distance.toFloat()/travel).coerceIn(0f,1f)
            return (limit*t*t*(3f-2f*t)).roundToInt()
        }
        val source=if(filters!=null)obtainGraphicsLayer() else null
        val crop=IntSize(size.width.roundToInt(),band)
        fun strip(effect:RenderEffect?)=if(effect==null)null else obtainGraphicsLayer().apply {
            clip=true
            renderEffect=effect
        }
        val topLayer=strip(filters?.first)
        val bottomLayer=strip(filters?.second)
        val fade=if(filters==null)Brush.verticalGradient(
            listOf(surface,surface.copy(alpha=.85f),surface.copy(alpha=.50f),surface.copy(alpha=.15f),surface.copy(alpha=0f)),
            endY=limit.coerceAtLeast(1).toFloat()) else null

        onDrawWithContent {
            if(bottom<=0f || crop.width<=0){drawContent();return@onDrawWithContent}
            // Read scroll state in drawing only. Near the start/end slide the
            // gradient out with the remaining content instead of switching it off.
            val top=when{
                !list.canScrollBackward->0
                list.firstVisibleItemIndex>0->limit
                else->extent(list.firstVisibleItemScrollOffset)
            }
            val lower=if(!list.canScrollForward)0 else {
                val layout=list.layoutInfo
                val last=layout.visibleItemsInfo.lastOrNull()
                if(last==null || last.index<layout.totalItemsCount-1)limit else
                    extent(last.offset+last.size+layout.afterContentPadding-layout.viewportEndOffset)
            }
            if(source==null){
                clipRect(bottom=bottom){
                    this@onDrawWithContent.drawContent()
                    val stripSize=Size(size.width,limit.toFloat())
                    if(top>0)translate(top=(top-limit).toFloat()){drawRect(checkNotNull(fade),size=stripSize)}
                    if(lower>0)translate(top=bottom+limit-lower){
                        scale(1f,-1f,Offset.Zero){drawRect(checkNotNull(fade),size=stripSize)}
                    }
                }
                return@onDrawWithContent
            }
            if(top==0 && lower==0){drawContent();return@onDrawWithContent}
            source.record {this@onDrawWithContent.drawContent()}
            clipRect(top=top.toFloat(),bottom=bottom-lower){drawLayer(source)}
            fun drawStrip(layer:GraphicsLayer?,y:Float){
                if(layer==null)return
                layer.record(size=crop){
                    scale(1f,1f/stretch,Offset.Zero){translate(top=-y){drawLayer(source)}}
                }
                translate(top=y){scale(1f,stretch,Offset.Zero){drawLayer(layer)}}
            }
            clipRect(bottom=bottom){
                if(top>0)drawStrip(topLayer,(top-limit).toFloat())
                if(lower>0)drawStrip(bottomLayer,bottom-lower)
            }
        }
    }
}

@RequiresApi(31)
private fun edgeEffect(height:Int,top:Boolean):RenderEffect {
    if(Build.VERSION.SDK_INT>=33){
        fun pass(horizontal:Boolean):android.graphics.RenderEffect {
            val shader=RuntimeShader(edgeShader)
            shader.setFloatUniform("height",height.toFloat())
            shader.setFloatUniform("topEdge",if(top)1f else 0f)
            shader.setFloatUniform("horizontal",if(horizontal)1f else 0f)
            return android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"content")
        }
        return android.graphics.RenderEffect.createChainEffect(pass(true),pass(false)).asComposeRenderEffect()
    }
    // Android 12 supports native Gaussian filtering but not programmable kernels.
    fun masked(effect:android.graphics.RenderEffect,alpha:IntArray):android.graphics.RenderEffect {
        val colors=IntArray(alpha.size){alpha[if(top)it else alpha.lastIndex-it] shl 24}
        val mask=android.graphics.LinearGradient(0f,0f,0f,height.toFloat(),colors,null,android.graphics.Shader.TileMode.CLAMP)
        return android.graphics.RenderEffect.createBlendModeEffect(effect,
            android.graphics.RenderEffect.createShaderEffect(mask),android.graphics.BlendMode.DST_IN)
    }
    val blur=android.graphics.RenderEffect.createBlurEffect(height*.034f,height*.034f,android.graphics.Shader.TileMode.CLAMP)
    val sharp=android.graphics.RenderEffect.createOffsetEffect(0f,0f)
    return android.graphics.RenderEffect.createBlendModeEffect(masked(sharp,intArrayOf(0,4,43,159,255)),
        masked(blur,intArrayOf(0,36,85,56,0)),android.graphics.BlendMode.PLUS).asComposeRenderEffect()
}

// Separable Gaussian kernel. Fade premultiplied color and alpha together so
// the underlying theme (including translucent panels) is the contrast target.
private const val edgeShader="""
uniform shader content;
uniform float height;
uniform float topEdge;
uniform float horizontal;
half4 main(float2 p) {
    float t = mix(p.y / height, 1.0 - p.y / height, topEdge);
    float k = smoothstep(0.0, 1.0, t);
    float2 d = float2(horizontal, 1.0 - horizontal) * (min(height * 0.0185, 3.0) * k);
    half4 color = content.eval(p) * 0.204164;
    color += (content.eval(p-d) + content.eval(p+d)) * 0.180174;
    color += (content.eval(p-2.0*d) + content.eval(p+2.0*d)) * 0.123832;
    color += (content.eval(p-3.0*d) + content.eval(p+3.0*d)) * 0.066282;
    color += (content.eval(p-4.0*d) + content.eval(p+4.0*d)) * 0.027630;
    return color * (1.0 - horizontal * k);
}
"""
