package com.alky.aide

import android.animation.ValueAnimator
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal const val scrollBlurSteps=8

// Never allocate a full-screen texture for a stationary item. Each kernel
// is local to its layer, changes only with density and is built on demand.
internal class VerticalBlur(private val radiusPx:Float){
    private val filters=arrayOfNulls<RenderEffect>(scrollBlurSteps+1)
    fun at(level:Int):RenderEffect?=if(level==0)null else filters[level] ?:
        BlurEffect(0f,radiusPx*level/scrollBlurSteps,TileMode.Clamp).also {filters[level]=it}
}

internal fun toolArrivalBlur(progress:Float):Int {
    if(progress<=0f || progress>=.54f)return 0
    val t=((progress-.12f)/.42f).coerceIn(0f,1f)
    return (scrollBlurSteps*(1f-t*t*(3f-2f*t))).roundToInt()
}

/** Motion in dp/s, independent of pixel density and frame rate. Short bursts
 * are damped before applying a smooth threshold, so text stays sharp at reading speed. */
internal class ScrollVelocity {
    private var filtered=0f
    fun step(deltaDp:Float,elapsedMs:Float):Int {
        val dt=elapsedMs.coerceAtLeast(1f)
        val speed=(abs(deltaDp)*1000f/dt).coerceAtMost(5200f)
        val response=if(speed>filtered)31f else 54f
        filtered+=(speed-filtered)*(1f-exp(-dt/response))
        val t=((filtered-950f)/2350f).coerceIn(0f,1f)
        return (scrollBlurSteps*t*t*(3f-2f*t)).roundToInt()
    }
}

// Following a few lines of text moves much less than a fling. Give those
// steps a lower threshold while ignoring subpixel layout corrections.
internal fun autoScrollSample(deltaDp:Float):Float =
    if(abs(deltaDp)<.65f)0f else (deltaDp*9f).coerceIn(-76f,76f)

/** Consume no gestures. Only scroll distances drive the filter, never a
 * remeasured row or a change to the height of the floating composer. */
internal class ScrollMotion(private val list:LazyListState,private val density:Float,
    context:Context,private val scope:CoroutineScope):NestedScrollConnection {
    private val access=context.getSystemService(AccessibilityManager::class.java)
    private var tracking=false
    private var sampling=false
    private var following=false
    private var distance=0f
    private var began=0L
    var level by mutableIntStateOf(0)
        private set

    override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
        if(!list.isScrollInProgress || consumed.y==0f)return Offset.Zero
        if(!tracking){
            if(source!=NestedScrollSource.UserInput || !ValueAnimator.areAnimatorsEnabled() ||
                access.isTouchExplorationEnabled)return Offset.Zero
            tracking=true
        }
        sample(consumed.y)
        return Offset.Zero
    }

    // Programmatic LazyList seeks skip nested scroll. Feed the same velocity
    // filter from genuine vertical pointer travel only, never a tap or reflow.
    fun scrub(deltaPx:Float,gain:Float){
        if(deltaPx==0f || !ValueAnimator.areAnimatorsEnabled() || access.isTouchExplorationEnabled)return
        sample(deltaPx*gain.coerceIn(1f,10f))
    }

    fun follow(consumedPx:Float){
        val weighted=autoScrollSample(consumedPx/density)
        if(weighted==0f)return
        if(!following && (!ValueAnimator.areAnimatorsEnabled() || access.isTouchExplorationEnabled))return
        if(!sampling)distance=0f
        following=true
        sample(weighted*density)
    }

    private fun sample(delta:Float){
        if(!sampling && !following){
            // A slow drag does not need its own frame clock. Accumulate
            // high-rate input so several subpixel events can still start it.
            val now=System.nanoTime()
            val elapsed=now-began
            if(began==0L || elapsed>60_000_000L){
                began=now
                distance=0f
                if(abs(delta)<density*16f)return
            }
            distance+=delta
            if(abs(distance)<density*16f){
                if(elapsed<12_000_000L)return
                if(abs(distance)<density*(elapsed/1_000_000f)*.90f){
                    distance=0f
                    began=now
                    return
                }
            }
        }
        if(following || sampling)distance+=delta
        if(!sampling){
            sampling=true
            scope.launch {
                val speed=ScrollVelocity()
                var last=0L
                var idleMs=0f
                try {
                    do {
                        withFrameNanos {now->
                            val elapsed=if(last==0L)16f else (now-last)/1_000_000f
                            last=now
                            val strength=speed.step(distance/density,elapsed)
                            level=if(following && !tracking)strength.coerceAtMost(5) else strength
                            idleMs=if(distance==0f)idleMs+elapsed else 0f
                            distance=0f
                        }
                    // A stationary finger can hold the drag open indefinitely.
                    }while(level>0 || (idleMs<64f && (following || list.isScrollInProgress)))
                }finally{
                    distance=0f
                    level=0
                    tracking=false
                    following=false
                    sampling=false
                }
            }
        }
    }

    override suspend fun onPostFling(consumed:Velocity,available:Velocity):Velocity {
        tracking=false
        began=0L
        return Velocity.Zero
    }
}
