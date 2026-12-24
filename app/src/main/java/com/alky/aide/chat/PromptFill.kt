package com.alky.aide

import android.animation.ValueAnimator
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp

// A suggestion is one real edit. Only the inserted range changes colour.
// Keep the request local to the composer, out of the shared draft and history.
@Stable internal class PromptFill {
    class Request(val text:String,val start:Int,val end:Int)
    var request by mutableStateOf<Request?>(null)
        private set

    fun start(text:String,from:Int=0,to:Int=text.length){
        request=if(from in 0 until to && to<=text.length)Request(text,from,to) else null
    }

    fun finish(current:Request){if(request===current)request=null}
}

@Composable internal fun rememberPromptPicker(fill:PromptFill,edit:(String)->Unit):(String)->Unit {
    val latest by rememberUpdatedState(edit)
    return remember(fill){ {text:String->
        // An action may prepend a command to the user's existing text.
        fill.start(text,to=text.indexOf('\n').takeIf {it>=0} ?: text.length)
        latest(text)
    } }
}

private class InkLine(val path:Path,val left:Float,val right:Float,val rtl:Boolean)

@Composable internal fun promptFillEffect(fill:PromptFill,text:String,layout:TextLayoutResult?,
    accent:Color,preview:Color):Modifier {
    val request=fill.request ?: return Modifier
    val view=LocalView.current
    val active=LocalPanelActive.current
    val progress=remember(request){Animatable(0f)}
    LaunchedEffect(request,text,active){
        try {
            if(text!=request.text || !active || !ValueAnimator.areAnimatorsEnabled() ||
                view.context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled)return@LaunchedEffect
            val duration=350+minOf(180,(request.end-request.start)*6)
            progress.animateTo(1f,tween(duration,easing=CubicBezierEasing(.28f,.08f,.28f,1f)))
        }finally{fill.finish(request)}
    }
    if(layout==null || text!=request.text || layout.layoutInput.text.text!=text || !active)return Modifier
    // Mask the tint to the field's own alpha. Drawing a second copy of
    // antialiased glyphs would artificially thicken the highlighted text.
    return Modifier.graphicsLayer {compositingStrategy=CompositingStrategy.Offscreen}.drawWithCache {
        // Reuse the field's measured glyphs, including line breaks and bidi runs.
        // The caret ends at the insertion, so a tall draft is scrolled to its tail.
        val scroll=(layout.size.height-size.height).coerceAtLeast(0f)
        val first=layout.getLineForOffset(request.start)
        val last=layout.getLineForOffset(request.end-1)
        val lines=(first..last).mapNotNull {line->
            val start=maxOf(request.start,layout.getLineStart(line))
            val end=minOf(request.end,layout.getLineEnd(line,visibleEnd=true))
            if(start>=end || layout.getLineBottom(line)<=scroll)return@mapNotNull null
            val path=layout.getPathForRange(start,end)
            val bounds=path.getBounds()
            if(bounds.width<=0f)null else InkLine(path,bounds.left,bounds.right,
                layout.getParagraphDirection(start)==ResolvedTextDirection.Rtl)
        }
        val width=lines.sumOf { (it.right-it.left).toDouble() }.toFloat()
        val band=minOf(36.dp.toPx(),width*.42f).coerceAtLeast(1f)
        val clear=accent.copy(alpha=0f)
        val ink=listOf(clear,accent,accent,preview)
        onDrawWithContent {
            drawContent()
            var front=(width+2f*band)*progress.value-band
            clipRect {
                translate(top=-scroll){
                    for(line in lines){
                        val span=line.right-line.left
                        if(front<= -band){
                            drawPath(line.path,preview,blendMode=BlendMode.SrcAtop)
                        }else if(front<span+band){
                            val center=if(line.rtl)line.right-front else line.left+front
                            val radius=if(line.rtl)-band else band
                            drawPath(line.path,Brush.horizontalGradient(ink,center-radius,center+radius),
                                blendMode=BlendMode.SrcAtop)
                        }
                        front-=span
                    }
                }
            }
        }
    }
}
