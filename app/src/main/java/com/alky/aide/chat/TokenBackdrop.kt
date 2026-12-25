package com.alky.aide

import android.animation.ValueAnimator
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.Shader
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlinx.coroutines.isActive

internal val LocalTokenFlow=compositionLocalOf<TokenFlow?> {null}

// Some dynamic and custom themes supply almost identical accent hues.
internal fun tokenHues(primary:Color,tertiary:Color,dark:Boolean):Pair<Color,Color> {
    fun hsv(color:Color)=FloatArray(3).also {android.graphics.Color.colorToHSV(color.toArgb(),it)}
    val up=hsv(primary)
    val down=hsv(tertiary)
    // Keep a subtle cool/warm distinction even on a monochrome palette.
    if(up[1]<.1f || up[2]<.1f){
        val value=if(dark).97f else .58f
        return Color.hsv(205f,.52f,value) to Color.hsv(22f,.58f,value)
    }
    if(abs(up[0]-down[0]) in 70f..290f && down[1]>.22f)return primary to tertiary
    return primary to Color.hsv((up[0]+155f)%360f,if(dark).48f else .74f,if(dark).98f else .68f)
}

@Composable internal fun TokenBackdrop(flow:TokenFlow){
    if(!LocalDisplay.current.tokenFlow || !LocalPanelActive.current)return
    val raw=LocalTokenPrefs.current?.let {pref(it,tokenStyleKey,"").value}
    TokenLayer(flow,remember(raw){TokenStyle.decode(raw)})
}

// A null source is a self-contained local preview. It never attaches to a chat.
@Composable internal fun TokenLayer(flow:TokenFlow?,style:TokenStyle){
    val liveStyle by rememberUpdatedState(style)
    val colors=MaterialTheme.colorScheme
    val dark=colors.background.luminance()<.45f
    val (primary,secondary)=remember(colors.primary,colors.tertiary,dark){
        tokenHues(colors.primary,colors.tertiary,dark)
    }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val view=LocalView.current
    var active by remember(flow){mutableStateOf<TokenTrails?>(null)}
    val frame=remember(flow){mutableLongStateOf(0L)}
    val bitShare=if(flow==null)0 else style.bitShare
    LaunchedEffect(flow,lifecycle,view,bitShare){
        val access=view.context.getSystemService(AccessibilityManager::class.java)
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            val inbox=TokenInbox(bitShare)
            val batch=TokenInbox.Batch()
            val trails=TokenTrails()
            if(flow==null){
                batch.cache=CacheSignal(.4f) // Example contrast for the settings preview only.
                val motion=ValueAnimator.areAnimatorsEnabled() && !access.isTouchExplorationEnabled
                active=trails
                var next=0L
                do {
                    val now=if(motion)withInfiniteAnimationFrameNanos {it} else 0L
                    val emit=now>=next
                    if(emit){
                        val mix=liveStyle.bitShare
                        batch.up=(80L*(10-mix)+180L*32*mix)/10
                        batch.down=(48L*(10-mix)+96L*32*mix)/10
                        next=now+310_000_000L
                    }else {batch.up=0;batch.down=0}
                    trails.advance(now,batch,liveStyle.rate)
                    frame.longValue=now
                }while(motion && isActive)
                return@repeatOnLifecycle
            }
            flow.inbox=inbox
            try {
                while(isActive){
                    inbox.awaitData()
                    if(!ValueAnimator.areAnimatorsEnabled() || access.isTouchExplorationEnabled){
                        inbox.drain(batch)
                        continue
                    }
                    active=trails
                    // When consecutive frame callbacks are already late, yield
                    // a background draw to input and scrolling. Motion follows
                    // elapsed time, so this does not slow the streams down.
                    val rate=view.display?.refreshRate?.takeIf {it>0f} ?: 60f
                    val budget=(1_000_000_000L/rate).toLong()
                    var late=0
                    do {
                        val now=withFrameNanos {it}
                        val lag=System.nanoTime()-now
                        val scrolling=flow.scrolling?.invoke()==true
                        val threshold=if(scrolling)budget/4 else budget/2
                        late=if(lag in threshold..budget*4)late+1 else 0
                        if(late>=(if(scrolling)3 else 6)){
                            late=0
                            continue
                        }
                        inbox.drain(batch)
                        trails.advance(now,batch,liveStyle.rate)
                        frame.longValue=now
                    }while(trails.moving)
                }
            } finally {
                if(flow.inbox===inbox)flow.inbox=null
                active=null
            }
        }
    }

    // The muted grid is one repeated tile. Only the separate points layer
    // subscribes to frames, so neither messages nor the composer recompose.
    val spacing=style.pitch.dp
    val opacity=style.opacity
    Spacer(Modifier.fillMaxSize().graphicsLayer().drawWithCache {
        val step=pitch(size.width,size.height,spacing.roundToPx())
        val side=step-2*gap(step)
        val tile=Bitmap.createBitmap(step,step,Bitmap.Config.ARGB_8888)
        val gray=(((if(dark)7 else 5)*opacity+3)/6 shl 24) or (if(dark)0xffffff else 0)
        tile.setPixels(IntArray(side*side){gray},0,side,gap(step),gap(step),side,side)
        val paint=Paint().apply {shader=BitmapShader(tile,Shader.TileMode.REPEAT,Shader.TileMode.REPEAT)}
        onDrawBehind {drawContext.canvas.nativeCanvas.drawRect(0f,0f,size.width,size.height,paint)}
    })
    val trails=active ?: return
    Spacer(Modifier.fillMaxSize().graphicsLayer().drawWithCache {
        val step=pitch(size.width,size.height,spacing.roundToPx())
        val pixels=TokenPixels(ceil(size.width/step).toInt(),ceil(size.height/step).toInt(),step)
        // Keep the six existing brushes exact. Increase contrast for misses
        // even when the opacity slider is already at its upper limit.
        val accent=lerp(primary,if(dark)Color.White else Color.Black,.2f)
        val strength=intArrayOf(255,144,67,255,144,67,465,246)
        val paints=Array(strength.size){i->Paint().apply {
            color=when {i<3->primary; i<6->secondary; else->accent}.toArgb()
            strokeCap=Paint.Cap.SQUARE
            strokeWidth=(step-2*gap(step)).toFloat()
            alpha=((strength[i]*opacity+10)/20).coerceAtMost(255)
            isAntiAlias=false
        }}
        onDrawBehind {
            frame.longValue
            if(trails.moving){
                trails.render(pixels,liveStyle.tail)
                val canvas=drawContext.canvas.nativeCanvas
                for(i in paints.indices)if(pixels.sizes[i]>0){
                    canvas.drawPoints(pixels.points[i],0,pixels.sizes[i],paints[i])
                }
            }
        }
    })
}

private fun pitch(width:Float,height:Float,base:Int)=
    maxOf(4,base,ceil(sqrt(width*height/48000f)).toInt())
private fun gap(step:Int)=maxOf(1,(step+3)/7)
