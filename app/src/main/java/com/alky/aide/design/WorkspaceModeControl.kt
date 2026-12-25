package com.alky.aide

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.abs
import kotlin.math.sin

/** A single 48 dp touch row. The thumb is drawn underneath two real tab
 * targets, so TalkBack and keyboard users don't have to perform a drag. */
@Composable internal fun WorkspaceModeControl(device:Boolean,enabled:Boolean,change:(Boolean)->Unit,modifier:Modifier){
    val motion=checkNotNull(LocalWorkspaceMotion.current)
    val haptic=LocalTouch.current
    val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
    val colors=MaterialTheme.colorScheme
    val active=motion.active
    val allowed=enabled && !motion.locked
    var drag by remember {mutableFloatStateOf(Float.NaN)}
    val latest by rememberUpdatedState(change)
    val origin=if(device)1f else 0f
    val pressed=animateFloatAsState(if(drag.isNaN())0f else 1f,spring(.76f,620f),label="滑块按压")
    val fallback=animateFloatAsState(if(drag.isNaN())origin else drag,
        if(drag.isNaN())spring(.82f,520f) else snap(),label="滑块吸附")
    val progress=remember(motion,active,device){derivedStateOf {
        when{
            !drag.isNaN()->drag
            active->motion.thumb()
            motion.preparing && motion.grabbed!=null->motion.grabbed!!
            else->fallback.value.coerceIn(0f,1f)
        }
    }}
    val ink=colors.primary
    val track=colors.onSurface.copy(alpha=.073f)
    val surface=colors.surface
    val thumb=lerp(surface,ink,.065f)
    val gesture=Modifier.pointerInput(device,allowed,rtl){
        if(!allowed)return@pointerInput
        var displacement=0f
        var detent=device
        detectHorizontalDragGestures(onDragStart={
            displacement=0f
            drag=origin
            detent=device
            haptic?.play(TouchCue.Open)
        },onHorizontalDrag={event,delta->
            event.consume()
            displacement+=delta
            drag=(origin+displacement*(if(rtl)-2f else 2f)/size.width.coerceAtLeast(1)).coerceIn(0f,1f)
            if(detent!=(drag>=.5f)){
                detent=!detent
                haptic?.play(TouchCue.Detent)
            }
        },onDragEnd={
            val target=drag>=.5f
            val at=drag
            drag=Float.NaN
            if(target!=device && !at.isNaN()){
                motion.grabbed=at
                latest(target)
            }
        },onDragCancel={drag=Float.NaN})
    }
    Row(modifier.height(48.dp).selectableGroup().then(gesture)
        .graphicsLayer {alpha=if(enabled || motion.locked)1f else .56f}
        .drawWithCache {
            val height=34.dp.toPx().coerceAtMost(size.height)
            val y=(size.height-height)/2f
            val radius=CornerRadius(height/2)
            val pad=3.dp.toPx()
            val fill=Brush.verticalGradient(listOf(lerp(thumb,Color.White,.075f),thumb),y,y+height)
            val rim=Brush.verticalGradient(listOf(ink.copy(.32f),ink.copy(.11f)),y,y+height)
            onDrawBehind {
                val t=if(rtl)1-progress.value else progress.value
                val contact=pressed.value
                val wave=sin(t*3.141593f)
                val w=(size.width-2*pad)/2
                val stretch=w*.12f*wave
                val left=pad+t*w-stretch
                val top=y+pad-contact*1.4.dp.toPx()
                val extent=Size(w+2*stretch,size.height-2*top)
                val corner=CornerRadius(extent.height/2)
                drawRoundRect(track,Offset(0f,y),Size(size.width,height),radius)
                drawRoundRect(ink.copy(.06f+.07f*wave),Offset(left,top+1.3.dp.toPx()),extent,corner)
                drawRoundRect(fill,Offset(left,top),extent,corner)
                drawRoundRect(rim,Offset(left,top),extent,corner,style=Stroke(.8.dp.toPx()))
            }
        },verticalAlignment=Alignment.CenterVertically) {
        val fontScale=LocalDensity.current.fontScale
        val label=MaterialTheme.typography.labelMedium.copy(fontWeight=FontWeight.SemiBold,
            fontSize=(12.5f*fontScale.coerceAtMost(1.23f)/fontScale).sp,letterSpacing=.1.sp)
        repeat(2){index->
            val global=index==1
            val title=if(global)"全局" else "项目"
            Box(Modifier.weight(1f).fillMaxHeight()
                .selectable(device==global,interactionSource=null,indication=null,enabled=allowed,role=Role.Tab){
                    if(device!=global){
                        motion.grabbed=null
                        haptic?.play(TouchCue.Detent)
                        latest(global)
                    }
                }.semantics {contentDescription="切换到"+title+"模式"},contentAlignment=Alignment.Center){
                BasicText(title,Modifier.graphicsLayer {
                    val distance=abs(progress.value-index)
                    scaleX=1.025f-.075f*distance
                    scaleY=scaleX
                },style=label,maxLines=1,color={lerp(ink,colors.onSurfaceVariant,abs(progress.value-index))})
            }
        }
    }
}

// The small type mark morphs from a project folder to a globe. Its position
// follows the measured title, not the width of the longest possible title.
@Composable internal fun WorkspaceMark(type:String,clock:WorkspaceMotion){
    val scheme=MaterialTheme.colorScheme
    val device=type=="全局"
    if(type=="APK"){
        Box(Modifier.size(19.dp).background(scheme.primary.copy(.1f),CircleShape),contentAlignment=Alignment.Center){
            Glyph("release",13,tint=scheme.primary)
        }
        return
    }
    Canvas(Modifier.size(19.dp)){
        val t=if(clock.active)clock.global.value else if(device)1f else 0f
        val stroke=Stroke(1.2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
        val base=lerp(scheme.onSurfaceVariant,scheme.primary,t)
        val r=size.width
        drawRoundRect(base.copy(.098f),cornerRadius=CornerRadius(r*(.31f+.19f*t)))
        val x=center.x
        val y=center.y
        val rx=r*(.298f-.006f*t)
        val ry=r*(.20f+.092f*t)
        val top=y-ry+(1f-t)*.04f*r
        val edge=y+ry+(1f-t)*.04f*r
        val round=ry*(.32f+.68f*t)
        drawRoundRect(base,Offset(x-rx,top),Size(rx*2,edge-top),CornerRadius(round),style=stroke)
        if(t<1f){
            val h=.099f*r*(1-t)
            drawLine(base,Offset(x-rx*.82f,top),Offset(x-rx*.79f,top-h),stroke.width,StrokeCap.Round)
            drawLine(base,Offset(x-rx*.79f,top-h),Offset(x-rx*.19f,top-h),stroke.width,StrokeCap.Round)
            drawLine(base,Offset(x-rx*.19f,top-h),Offset(x,top),stroke.width,StrokeCap.Round)
        }
        if(t>0f){
            drawLine(base.copy(alpha=t),Offset(x-rx*t,y),Offset(x+rx*t,y),stroke.width)
            drawOval(base.copy(alpha=t),Offset(x-.45f*rx,y-ry),Size(rx*.90f,ry*2),style=stroke)
        }
    }
}
