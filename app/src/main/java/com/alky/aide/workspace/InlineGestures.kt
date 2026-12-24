package com.alky.aide

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Keep vertical scrolling, taps, long press and selection gestures with the editor. */
@Composable fun Modifier.completionSwipe(accept:()->Unit,dismiss:()->Unit,
    layout:TextLayoutResult?=null,at:Int=-1,length:Int=0):Modifier {
    val pick by rememberUpdatedState(accept)
    val ignore by rememberUpdatedState(dismiss)
    val metrics by rememberUpdatedState(layout)
    val count by rememberUpdatedState(length)
    return pointerInput(at){
        val threshold=44.dp.toPx()
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            if(at>=0){
                val text=metrics ?: return@awaitEachGesture
                if(at+count>text.layoutInput.text.length)return@awaitEachGesture
                val top=text.getLineTop(text.getLineForOffset(at))
                val bottom=text.getLineBottom(text.getLineForOffset(at+count))
                if(down.position.y !in top..bottom)return@awaitEachGesture
            }
            var dragging=false
            while(true){
                val event=awaitPointerEvent(PointerEventPass.Initial)
                val pointer=event.changes.singleOrNull {it.id==down.id} ?: break
                if(event.changes.size!=1 || pointer.isConsumed)break
                val distance=pointer.position-down.position
                if(!dragging){
                    if(pointer.uptimeMillis-down.uptimeMillis>=viewConfiguration.longPressTimeoutMillis)break
                    if(abs(distance.y)>viewConfiguration.touchSlop)break
                    if(abs(distance.x)>viewConfiguration.touchSlop && abs(distance.x)>abs(distance.y)*1.5f)dragging=true
                }
                if(dragging)pointer.consume()
                if(!pointer.pressed){
                    if(dragging && abs(distance.x)>=threshold && abs(distance.x)>abs(distance.y)*1.5f){
                        if(distance.x>0)pick() else ignore()
                    }
                    break
                }
            }
        }
    }
}

@Composable fun Modifier.completionInput(ghost:String,at:Int,layout:TextLayoutResult?,
    accept:(Boolean)->Unit,dismiss:()->Unit):Modifier {
    if(ghost.isEmpty())return this
    return completionSwipe({accept(false)},dismiss,layout,at,ghost.length).onPreviewKeyEvent {event->
        if(event.type!=KeyEventType.KeyDown || event.isAltPressed || event.isMetaPressed ||
            event.isCtrlPressed || event.isShiftPressed)return@onPreviewKeyEvent false
        when(event.key){
            Key.Tab->{accept(false);true}
            Key.Escape->{dismiss();true}
            else->false
        }
    }
}
