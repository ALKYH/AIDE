package com.alky.aide

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.nestedscroll.nestedScroll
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

// The optional layer is the visible, filtered viewport. Keep fixed controls
// and the composer's own glass sample outside its motion blur.
@Composable internal fun rememberScrollMotion(list:LazyListState):ScrollMotion? {
    val view=LocalView.current
    if(Build.VERSION.SDK_INT<31 || !view.isHardwareAccelerated)return null
    val density=LocalDensity.current.density
    val scope=rememberCoroutineScope()
    return remember(list,density,view){ScrollMotion(list,density,view.context,scope)}
}

@Composable internal fun Modifier.chatBackdrop(scene:GraphicsLayer?,list:LazyListState,
    motion:ScrollMotion?=rememberScrollMotion(list)):Modifier {
    val view=LocalView.current
    if(Build.VERSION.SDK_INT<31 || !view.isHardwareAccelerated){
        if(scene==null)return this
        return drawWithContent {
            scene.record {this@drawWithContent.drawContent()}
            drawLayer(scene)
        }
    }
    val density=LocalDensity.current.density
    if(motion==null)return this
    val filters=remember(density){VerticalBlur(2.35f*density)}
    val reduced=remember(density){VerticalBlur(1.175f*density)}
    return nestedScroll(motion).drawWithCache {
        val layer=scene ?: obtainGraphicsLayer()
        val small=IntSize((size.width*.5f).roundToInt(),(size.height*.5f).roundToInt())
        onDrawWithContent {
            val level=motion.level
            if(level==0 && scene==null){
                drawContent()
            }else if(scene==null && level>=4 && small.width>0 && small.height>0){
                // Fast motion already suppresses high frequencies. Filter a
                // quarter of the pixels while keeping the same screen radius.
                val sx=small.width/size.width
                val sy=small.height/size.height
                layer.renderEffect=reduced.at(level)
                layer.record(size=small){
                    scale(sx,sy,Offset.Zero){this@onDrawWithContent.drawContent()}
                }
                scale(1f/sx,1f/sy,Offset.Zero){drawLayer(layer)}
            }else{
                // No offscreen filter when still. Quantize and reuse the small
                // vertical kernels instead of compiling an effect on each frame.
                layer.renderEffect=filters.at(level)
                layer.record {this@onDrawWithContent.drawContent()}
                drawLayer(layer)
            }
        }
    }
}

@Composable internal fun Modifier.conversationEdges(list:LazyListState,compact:Boolean,sample:GraphicsLayer?=null,rail:RailMotion?=null):Modifier {
    val accelerated=Build.VERSION.SDK_INT>=31 && LocalView.current.isHardwareAccelerated
    val density=LocalDensity.current
    val band=with(density){(if(compact)42.dp else 72.dp).roundToPx().coerceAtLeast(1)}
    val stationary=LocalStaticRenderEffects.current
    val filters=remember(band,accelerated,compact,stationary){
        if(accelerated && Build.VERSION.SDK_INT>=31){
            stationary?.edges(compact,band){edgeEffect(band,true) to edgeEffect(band,false)}
                ?: (edgeEffect(band,true) to edgeEffect(band,false))
        }else null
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
        // The composer heavily blurs its own background. Reuse the unfiltered
        // list recording, avoiding a second full-screen blur and both edge passes.
        val source=sample ?: if(filters!=null)obtainGraphicsLayer() else null
        val crop=IntSize(size.width.roundToInt(),band)
        fun strip(effect:RenderEffect?)=if(effect==null)null else obtainGraphicsLayer().apply {
            clip=true
            renderEffect=effect
        }
        val topLayer=strip(filters?.first)
        val bottomLayer=strip(filters?.second)
        var topOrigin=Float.NaN
        var bottomOrigin=Float.NaN
        val fade=if(filters==null)Brush.verticalGradient(
            listOf(surface,surface.copy(alpha=.85f),surface.copy(alpha=.50f),surface.copy(alpha=.15f),surface.copy(alpha=0f)),
            endY=limit.coerceAtLeast(1).toFloat()) else null

        onDrawWithContent {
            // The scaled list no longer extends behind the composer. Slide its
            // bottom edge up and keep the sought prompt sharp at the top.
            val open=rail?.open?.value?.coerceIn(0f,1f) ?: 0f
            val bottom=size.height-if(open>0f)list.layoutInfo.afterContentPadding*open else 0f
            if(bottom<=0f || crop.width<=0){drawContent();return@onDrawWithContent}
            // Read scroll state in drawing only. Near the start/end slide the
            // gradient out with the remaining content instead of switching it off.
            val top=((1f-open)*when{
                !list.canScrollBackward->0
                list.firstVisibleItemIndex>0->limit
                else->extent(list.firstVisibleItemScrollOffset)
            }).roundToInt()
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
            if(top==0 && lower==0 && sample==null && open==0f){drawContent();return@onDrawWithContent}
            source.record {this@onDrawWithContent.drawContent()}
            clipRect(top=top.toFloat(),bottom=bottom-lower){drawLayer(source)}
            fun drawStrip(layer:GraphicsLayer?,y:Float){
                if(layer==null)return
                // A layer references the live list recording. The crop changes
                // only while the first or last row crosses its edge.
                if(y!=(if(layer===topLayer)topOrigin else bottomOrigin)){
                    layer.record(size=crop){
                        scale(1f,1f/stretch,Offset.Zero){translate(top=-y){drawLayer(source)}}
                    }
                    if(layer===topLayer)topOrigin=y else bottomOrigin=y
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
        val shader=RuntimeShader(edgeShader)
        shader.setFloatUniform("height",height.toFloat())
        shader.setFloatUniform("topEdge",if(top)1f else 0f)
        return android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"content").asComposeRenderEffect()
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

// One full-resolution Gaussian approximation per edge. The inner diagonals
// and outer axial taps share the old per-axis variance, without an intermediate
// render target. Fade premultiplied color and alpha into the underlying theme.
private const val edgeShader="""
uniform shader content;
uniform float height;
uniform float topEdge;
half4 main(float2 p) {
    float t = mix(p.y / height, 1.0 - p.y / height, topEdge);
    float k = smoothstep(0.0, 1.0, t);
    float d = min(height * 0.0185, 3.0) * k;
    float2 a = float2(1.65, 1.65) * d;
    float2 b = float2(1.65, -1.65) * d;
    float2 c = float2(3.5, 0.) * d;
    half4 color = content.eval(p) * 0.2;
    color += (content.eval(p+a) + content.eval(p-a) + content.eval(p+b) + content.eval(p-b)) * 0.112;
    color += (content.eval(p+c) + content.eval(p-c) + content.eval(p+c.yx) + content.eval(p-c.yx)) * 0.088;
    return color * (1.0 - k);
}
"""
