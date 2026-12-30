package com.alky.aide

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable internal fun QueueManager(queue:PromptQueue,scroll:ScrollState,modifier:Modifier,limit:Dp,
    close:()->Unit,edit:(PendingPrompt)->Unit){
    val colors=MaterialTheme.colorScheme
    Surface(modifier.padding(bottom=8.dp).heightIn(max=limit),
        shape=ComposerShape,color=colors.surfaceContainerHigh,
        border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.32f)),shadowElevation=5.dp){
        Box(Modifier.padding(queueInset)){QueueRows(queue,scroll,close,edit)}
    }
}

@Composable internal fun QueueEditor(item:PendingPrompt,actions:PromptActions,cancel:()->Unit,close:()->Unit){
    val draft=actions.draft
    val canRestore=draft.text.isEmpty() && draft.path.isEmpty() && draft.files.isEmpty() && draft.devices.isEmpty()
    val touch=LocalTouch.current
    var value by remember(item){mutableStateOf(TextFieldValue(item.text,TextRange(item.text.length)))}
    val focus=remember {FocusRequester()}
    val colors=MaterialTheme.colorScheme
    val valid=remember(value.text){item.copy(text=value.text).queueable}
    Surface(Modifier.fillMaxWidth(),shape=ComposerShape,color=colors.surface,
        border=BorderStroke(1.dp,colors.primary.copy(alpha=.35f)),shadowElevation=3.dp){
        Column(Modifier.padding(horizontal=10.dp,vertical=9.dp)){
            BasicTextField(value,{value=it},Modifier.fillMaxWidth().focusRequester(focus)
                .semantics {contentDescription=uiString(R.string.chat_queue_edit)}.padding(horizontal=16.dp,vertical=12.dp),
                textStyle=chatBody().copy(color=colors.onSurface),maxLines=4,cursorBrush=SolidColor(colors.primary))
            Row(Modifier.fillMaxWidth().padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically){
                if(canRestore)ActionIcon("undo",uiString(R.string.chat_queue_restore),value.text==item.text){
                    val index=actions.queue.waiting.indexOfFirst {it===item}
                    if(index>=0)actions.restore(index)
                    close()
                }
                Spacer(Modifier.weight(1f))
                ActionIcon("close",uiString(R.string.chat_edit_cancel),onClick=cancel)
                WorkbenchIcon("check",uiString(R.string.chat_queue_save),valid,prominent=true){
                    if(actions.queue.edit(item,value.text)){
                        touch?.play(TouchCue.Success)
                        cancel()
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit){focus.requestFocus()}
}

private class QueueMotion(val queue:PromptQueue,val scroll:ScrollState,val step:Float,val touch:InteractionHaptics?){
    var lifted by mutableIntStateOf(-1)
    var slot by mutableIntStateOf(-1)
    var moving by mutableStateOf(false)
    var center by mutableFloatStateOf(0f)
    var swiping by mutableIntStateOf(-1)
    var offset by mutableFloatStateOf(0f)
    var armed by mutableStateOf(false)
    var removed by mutableStateOf<List<PendingPrompt>?>(null)
    var leaving by mutableIntStateOf(-1)

    fun lift(index:Int){
        lifted=index
        slot=index
        center=(index+.5f)*step-scroll.value
        touch?.play(TouchCue.Open)
    }
    fun locate(){
        val next=((center+scroll.value)/step).toInt().coerceIn(0,queue.waiting.lastIndex)
        if(slot!=next)touch?.play(TouchCue.Detent)
        slot=next
    }
    fun swipe(index:Int,x:Float,width:Int){
        swiping=index
        offset=x.coerceIn(-width.toFloat(),0f)
        val ready=-offset>=width*.36f
        if(ready!=armed)touch?.play(if(ready)TouchCue.Limit else TouchCue.Detent)
        armed=ready
    }
    fun remove(index:Int){
        if(removed!=null || index !in queue.waiting.indices)return
        // Commit on release, even if the popup closes during the exit.
        removed=queue.waiting.toList()
        leaving=index
        queue.remove(index)
        touch?.play(TouchCue.Off)
    }
    fun reset(){
        moving=false
        lifted=-1
        slot=-1
        swiping=-1
        offset=0f
        armed=false
    }
    fun rowY(index:Int):Float {
        if(index==lifted)return center+scroll.value-step/2
        val other=when {
            lifted<0->index
            index>lifted && index<=slot->index-1
            index<lifted && index>=slot->index+1
            else->index
        }
        return other*step
    }
}

// A single stationary detector owns the viewport. Before the hold timeout a
// vertical gesture belongs to scrolling. Afterwards it belongs to reordering.
private fun Modifier.queueGestures(m:QueueMotion,edit:(PendingPrompt)->Unit)=pointerInput(m){
    awaitEachGesture {
        val down=awaitFirstDown(pass=PointerEventPass.Initial)
        if(m.removed!=null || m.scroll.isScrollInProgress)return@awaitEachGesture
        val index=((down.position.y+m.scroll.value)/m.step).toInt()
        val item=m.queue.waiting.getOrNull(index) ?: return@awaitEachGesture
        val slop=viewConfiguration.touchSlop
        try {
            val early=withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis){
                while(true){
                    val finger=awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                        ?.takeIf {it.id==down.id && !it.isConsumed} ?: break
                    val delta=finger.position-down.position
                    if(delta.getDistance()>slop){
                        if(finger.pressed && delta.x<0 && -delta.x>=abs(delta.y)*1.2f){
                            m.swipe(index,delta.x,size.width)
                            finger.consume()
                        }
                        break
                    }
                    if(!finger.pressed){
                        finger.consume()
                        m.touch?.play(TouchCue.Open)
                        edit(item)
                        break
                    }
                }
                true
            }
            if(early!=null){
                if(m.swiping>=0)while(true){
                    val finger=awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                        ?.takeIf {it.id==down.id && !it.isConsumed} ?: break
                    finger.consume()
                    m.swipe(index,finger.position.x-down.position.x,size.width)
                    if(!finger.pressed){
                        if(m.armed)m.remove(index)
                        break
                    }
                }
                return@awaitEachGesture
            }
            m.lift(index)
            val start=m.center
            while(true){
                val finger=awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()?.takeIf {it.id==down.id} ?: break
                finger.consume()
                val dy=finger.position.y-down.position.y
                if(abs(dy)>slop)m.moving=true
                m.center=(start+dy).coerceIn(0f,size.height.toFloat())
                m.locate()
                if(!finger.pressed){
                    val moved=m.queue.move(index,m.slot)
                    m.touch?.play(if(moved)TouchCue.Success else TouchCue.Close)
                    break
                }
            }
        }finally{m.reset()}
    }
}

@Composable private fun QueueRows(queue:PromptQueue,scroll:ScrollState,close:()->Unit,edit:(PendingPrompt)->Unit){
    val step=with(LocalDensity.current){queuePitch.toPx()}
    val touch=LocalTouch.current
    val m=remember(queue,scroll,step,touch){QueueMotion(queue,scroll,step,touch)}
    val rows=m.removed ?: queue.waiting
    val height by animateDpAsState(queuePitch*rows.size,tween(195),label="移除收拢")
    LaunchedEffect(m.removed){
        if(m.removed==null)return@LaunchedEffect
        delay(185)
        if(queue.waiting.isEmpty())close() else {
            m.leaving=-1
            m.removed=null
        }
    }
    // No frame loop while holding still, or once an edge has been reached.
    LaunchedEffect(m.moving){
        if(!m.moving)return@LaunchedEffect
        snapshotFlow {m.center}.collect {y->
            val edge=step*.85f
            val speed=when {
                y<edge -> y-edge
                y>scroll.viewportSize-edge -> y-scroll.viewportSize+edge
                else->return@collect
            }
            var then=withFrameNanos {it}
            while(m.moving && y==m.center){
                val now=withFrameNanos {it}
                if(!m.moving || y!=m.center || scroll.dispatchRawDelta(speed*8f*((now-then)/1e9f).coerceAtMost(.04f))==0f)break
                m.locate()
                then=now
            }
        }
    }
    Box(Modifier.fillMaxWidth().testTag("queue-viewport").queueGestures(m,edit).verticalScroll(scroll)){
        Box(Modifier.fillMaxWidth().height(height)){
            rows.forEachIndexed {i,item->key(item.rowKey){
                QueueRow(item,i,m,edit)
            }}
        }
    }
}

@Composable private fun QueueRow(item:PendingPrompt,index:Int,m:QueueMotion,edit:(PendingPrompt)->Unit){
    val colors=MaterialTheme.colorScheme
    val held=m.lifted==index
    val exiting=m.leaving==index
    val armed=m.swiping==index && m.armed
    val lift=animateFloatAsState(if(held)1f else 0f,panelSpring(),label="提起请求")
    val y=animateFloatAsState(m.rowY(index),spring(.92f,if(held)3200f else 585f),label="排列请求")
    var width by remember {mutableIntStateOf(1)}
    val dx=animateFloatAsState(when {
        exiting -> -width.toFloat()
        m.swiping==index -> m.offset*.65f
        else->0f
    },if(exiting)tween(160) else spring(.9f,2200f),label="左滑请求")
    val reveal=animateFloatAsState(if(armed || exiting)1f else 0f,tween(120),label="删除阈值")
    val shape=RoundedCornerShape(21.dp)
    Box(Modifier.fillMaxWidth().height(queuePitch).zIndex(if(held)1f else 0f)
        .offset {IntOffset(0,y.value.roundToInt())}.onSizeChanged {width=it.width}.testTag("queued-$index")
        .semantics(mergeDescendants=true){
            onClick(uiString(R.string.chat_edit_request)){edit(item);true}
            customActions=buildList {
                if(index>0)add(CustomAccessibilityAction(uiString(R.string.chat_up)){m.queue.move(index,index-1)})
                if(index<m.queue.waiting.lastIndex)add(CustomAccessibilityAction(uiString(R.string.chat_down)){m.queue.move(index,index+1)})
                add(CustomAccessibilityAction(uiString(R.string.chat_delete_request)){m.remove(index);true})
            }
        }){
        Box(Modifier.fillMaxSize().padding(vertical=3.dp).clip(shape)){
            Box(Modifier.matchParentSize().graphicsLayer {
                alpha=if(exiting)(1f+dx.value/width).coerceIn(0f,1f) else (-dx.value/54.dp.toPx()).coerceIn(0f,1f)
            }.background(colors.errorContainer).padding(end=16.dp),contentAlignment=Alignment.CenterEnd){
                Box(Modifier.graphicsLayer {scaleX=.85f+.3f*reveal.value;scaleY=scaleX}){
                    Glyph("trash",20,tint=colors.onErrorContainer)
                }
            }
        }
        // Keep the title readable and both ends round until release. Only
        // the swiped row changes width, the surrounding list stays still.
        RequestBubble(item,Modifier.layout {measurable,bounds->
            val w=bounds.maxWidth
            val shrink=(-dx.value).roundToInt().coerceIn(0,w/2)
            val row=measurable.measure(bounds.copy(minWidth=w-shrink,maxWidth=w-shrink))
            layout(w,row.height){
                row.placeWithLayer(0,0){
                    translationX=(dx.value+w/2).coerceAtMost(0f)
                    alpha=(2f+2f*dx.value/w.coerceAtLeast(1)).coerceIn(0f,1f)
                    scaleX=1f-.035f*lift.value
                    scaleY=1f+.025f*lift.value
                    shadowElevation=6.dp.toPx()*lift.value
                    this.shape=shape
                }
            }
        }){
            Canvas(Modifier.padding(end=11.dp).size(16.dp)){
                val color=if(held)colors.primary else colors.onSurfaceVariant.copy(alpha=.40f)
                for(row in -1..1)for(col in -1..1 step 2){
                    drawCircle(color,1.15.dp.toPx(),center+Offset(col*2.35.dp.toPx(),row*4.5.dp.toPx()))
                }
            }
        }
    }
}
