package com.alky.aide

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.*

/** Root coordinates keep the handoff aligned while the IME and dock move. No bitmap of the draft is retained. */
internal class SendMotion {
    var source:Rect?=null
    var field:Rect?=null
    var current by mutableStateOf<Flight?>(null)
    class Flight(val offset:Int,val text:String,val surface:Rect,val input:Rect){
        val progress=Animatable(0f)
        var target by mutableStateOf<Rect?>(null)
    }
    fun begin(offset:Int,text:String){
        val surface=source ?: return
        val input=field ?: return
        if(text.isBlank() || surface.isEmpty || input.isEmpty || !ValueAnimator.areAnimatorsEnabled())return
        current=Flight(offset,text.take(1200),surface,input)
    }
    fun reset(){current=null;source=null;field=null}
}

internal val LocalSendMotion=staticCompositionLocalOf<SendMotion?> {null}
private fun LayoutCoordinates.frame()=Rect(positionInRoot(),size.toSize())

@Composable internal fun Modifier.composerMotion():Modifier {
    val motion=LocalSendMotion.current ?: return this
    val flight=motion.current
    val placed=onGloballyPositioned {motion.source=it.frame()}
    if(flight==null)return placed
    return placed.graphicsLayer {
        val p=flight.progress.value
        val recoil=sin(p*PI.toFloat()*2f)*(1f-p)
        scaleX=1f-.026f*recoil
        scaleY=1f-.068f*recoil
        translationY=5.dp.toPx()*recoil
    }
}
@Composable internal fun Modifier.sendField():Modifier {
    val motion=LocalSendMotion.current ?: return this
    return onGloballyPositioned {motion.field=it.frame()}
}
@Composable internal fun Modifier.revealPlaceholder():Modifier {
    val flight=LocalSendMotion.current?.current ?: return this
    return graphicsLayer {alpha=((flight.progress.value-.18f)/.26f).coerceIn(0f,1f)}
}
@Composable internal fun Modifier.bubbleArrival(offset:Int):Modifier {
    val motion=LocalSendMotion.current ?: return this
    val flight=motion.current?.takeIf {it.offset==offset} ?: return this
    val density=LocalDensity.current
    return onGloballyPositioned {
        // The Markdown view may need another frame to finish measuring its first span.
        if(it.size.width>with(density){32.dp.toPx()} && it.size.height>with(density){22.dp.toPx()})
            flight.target=it.frame()
    }.graphicsLayer {alpha=handoff(flight.progress.value)}
}

private fun handoff(p:Float)=((p-.73f)/.25f).coerceIn(0f,1f)
private fun mix(a:Float,b:Float,t:Float)=a+(b-a)*t
internal fun flightRect(start:Rect,end:Rect,p:Float):Rect {
    val travel=FastOutSlowInEasing.transform(p)
    val stretch=sin(p*PI.toFloat())
    val x=FastOutSlowInEasing.transform(((p-.035f)/.92f).coerceIn(0f,1f))
    val width=mix(start.width,end.width,x)*(1f-.055f*stretch)
    val height=mix(start.height,end.height,LinearOutSlowInEasing.transform(p))*(1f+.085f*stretch)
    val center=Offset(mix(start.center.x,end.center.x,x),mix(start.center.y,end.center.y,travel))
    return Rect(center-Offset(width/2,height/2),Size(width,height))
}

/** Split only at the two measured line boundaries. A wrapped word can move to its
 * next baseline without clipping it against the shrinking edge or laying out text per frame. */
private data class TextRun(val clip:Rect,val shift:Offset)
private fun lineMoves(from:TextLayoutResult,to:TextLayoutResult):List<TextRun> {
    if(from.lineCount==1 && to.lineCount==1)return emptyList()
    val last=minOf(from.getLineEnd(from.lineCount-1),to.getLineEnd(to.lineCount-1))
    var pos=0
    return buildList {
        while(pos<last){
            val a=from.getLineForOffset(pos)
            val b=to.getLineForOffset(pos)
            val end=minOf(from.getLineEnd(a),to.getLineEnd(b))
            if(end<=pos)break
            val startBox=from.getBoundingBox(pos)
            val endBox=from.getBoundingBox(end-1)
            val x1=minOf(startBox.left,endBox.left)
            val x2=maxOf(startBox.right,endBox.right)
            val dx=to.getBoundingBox(pos).left-startBox.left
            val dy=to.getLineTop(b)-from.getLineTop(a)
            if(x2>x1)add(TextRun(Rect(x1,from.getLineTop(a),x2,from.getLineBottom(a)),Offset(dx,dy)))
            pos=end
        }
    }
}

@Composable internal fun SendOverlay(motion:SendMotion){
    val flight=motion.current ?: return
    val colors=MaterialTheme.colorScheme
    val style=chatBody().copy(color=colors.onSurface)
    val measurer=rememberTextMeasurer()
    val source=flight.surface
    val field=flight.input
    val layout=remember(flight,measurer,style){measurer.measure(flight.text,style,
        maxLines=5,constraints=Constraints(maxWidth=field.width.roundToInt().coerceAtLeast(1)))}
    val density=LocalDensity.current
    val targetWidth by remember(flight,density){derivedStateOf {
        flight.target?.let {maxOf(1,it.width.roundToInt()-with(density){16.dp.roundToPx()}*2)}
    }}
    val runs=remember(flight,layout,targetWidth){
        val width=targetWidth
        if(width==null || layout.lineCount<2)emptyList() else
            lineMoves(layout,measurer.measure(flight.text,style,maxLines=8,constraints=Constraints(maxWidth=width)))
    }
    var origin by remember {mutableStateOf(Offset.Zero)}
    LaunchedEffect(flight){
        // Off-screen targets and navigation must not leave a hidden message behind.
        if(withTimeoutOrNull(450){snapshotFlow {flight.target}.first {it!=null}}!=null)
            flight.progress.animateTo(1f,tween(525,easing=LinearEasing))
        if(motion.current===flight)motion.current=null
    }
    val outline=remember(flight){Path()}
    Canvas(Modifier.fillMaxSize().onGloballyPositioned {origin=it.positionInRoot()}.graphicsLayer {clip=true}){
        val target=flight.target ?: source
        val p=flight.progress.value
        val t=FastOutSlowInEasing.transform(p)
        val rect=flightRect(source,target,p).translate(-origin)
        val radius=CornerRadius(mix(ComposerRadius.toPx(),21.dp.toPx(),t))
        val corner=CornerRadius(mix(ComposerRadius.toPx(),12.dp.toPx(),t))
        val opacity=1f-handoff(p)
        outline.reset()
        outline.addRoundRect(RoundRect(rect,radius,radius,corner,radius))
        val fill=androidx.compose.ui.graphics.lerp(colors.surfaceContainerHigh,colors.primaryContainer,t)
        drawPath(outline,colors.primary.copy(alpha=.075f*opacity),style=Stroke(5.dp.toPx()*(1f-t)+.1f))
        val lift=(p/.23f).coerceAtMost(1f)
        drawPath(outline,fill.copy(alpha=opacity*(.16f+.8f*lift-.30f*t)))
        drawPath(outline,colors.primary.copy(alpha=.28f*(1f-t)*opacity),style=Stroke(1.dp.toPx()))
        val x=rect.left+mix(field.left-source.left,16.dp.toPx(),t)
        val y=rect.top+mix(field.top-source.top,11.dp.toPx(),t)
        val stretch=sin(p*PI.toFloat())
        clipPath(outline){
            scale(1f-.042f*stretch,1f+.048f*stretch,Offset(x,y)){
                if(runs.isEmpty())drawText(layout,topLeft=Offset(x,y),alpha=opacity)
                else for(run in runs){
                    val start=Offset(x,y)+run.shift*t
                    val bounds=run.clip.translate(start)
                    clipRect(bounds.left,bounds.top,bounds.right,bounds.bottom){
                        drawText(layout,topLeft=start,alpha=opacity)
                    }
                }
            }
        }
    }
}
