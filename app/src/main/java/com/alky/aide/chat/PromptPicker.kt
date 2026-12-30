package com.alky.aide

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

private class PromptPicker(val queue:PromptQueue,val touch:InteractionHaptics?,val dismissInput:()->Unit){
    var visible by mutableStateOf(false)
    var dragging by mutableStateOf(false)
    var selected by mutableIntStateOf(-1)
    var editing by mutableStateOf<PendingPrompt?>(null)
    var entry:PendingPrompt?=null
    var rows:List<PendingPrompt> = emptyList()
    var heldOpen=false
    var dropped=false
    var field:LayoutCoordinates?=null
    var originY=0f
    var busyPress by mutableStateOf(false)
    var pointer by mutableStateOf(Offset.Unspecified)
    var viewport:LayoutCoordinates?=null
    val slots=mutableMapOf<Int,LayoutCoordinates>()

    fun open(draft:PendingPrompt?,hold:Boolean){
        queue.choosing=true
        rows=queue.waiting.toList()
        heldOpen=hold
        dropped=false
        slots.clear()
        viewport=null
        originY=field?.takeIf {it.isAttached}?.let {it.positionInWindow().y+it.size.height/2f} ?: 0f
        entry=draft
        dragging=hold
        selected=-1
        pointer=Offset.Unspecified
        visible=true
        touch?.play(TouchCue.Open)
    }
    fun close(){
        editing=null
        queue.choosing=false
        busyPress=false
        visible=false
        dragging=false
        pointer=Offset.Unspecified
    }
    fun move(point:Offset){
        pointer=point
        val next=if(point.isSpecified && viewport?.containsPoint(point)==true)
            slots.entries.firstOrNull {it.value.containsPoint(point)}?.key ?: -1 else -1
        if(next>=0 && next!=selected)touch?.play(TouchCue.Detent)
        selected=next
    }
    fun finish(actions:PromptActions,index:Int){
        val captured=entry
        val inserted=visible && captured!=null && index in 0..queue.waiting.size && actions.insert(index,captured)
        if(inserted)dismissInput()
        dropped=inserted
        touch?.play(if(inserted)TouchCue.Success else TouchCue.Close)
        close()
    }
}

private fun LayoutCoordinates.containsPoint(point:Offset):Boolean {
    if(!isAttached)return false
    val local=screenToLocal(point)
    return local.x>=0 && local.x<size.width && local.y>=0 && local.y<size.height
}

private val LocalPicker=compositionLocalOf<PromptPicker?> {null}

@Composable internal fun holdingQueueButton()=LocalPicker.current?.busyPress==true

@Composable internal fun movingQueueDraft()=LocalPicker.current?.dragging==true

@Composable internal fun queueDraftOpacity():State<Float>{
    val picker=LocalPicker.current
    val away=picker?.dragging==true
    return animateFloatAsState(if(away)0f else 1f,
        tween(105,delayMillis=if(away || picker?.dropped==true)0 else 148),label="草稿交接")
}

@Composable internal fun Modifier.queueDraftMotion():Modifier {
    val picker=LocalPicker.current ?: return this
    val opacity=queueDraftOpacity()
    return onGloballyPositioned {picker.field=it}.graphicsLayer {alpha=opacity.value}
}

// Observe the existing button in the Initial pass. A short press belongs to
// Miuix. After the timeout we own the entire gesture, including a cancelled up.
@Composable internal fun QueueSendButton(label:String,enabled:Boolean,waiting:Boolean,send:()->Unit){
    val picker=LocalPicker.current
    val actions=LocalPromptActions.current
    val latest by rememberUpdatedState(actions)
    val canPick=picker!=null && actions!=null && actions.draft.ready && enabled
    var coords by remember {mutableStateOf<LayoutCoordinates?>(null)}
    val held=picker?.dragging==true
    val scale=animateFloatAsState(when{held->.86f;enabled->1f;else->.94f},panelSpring(),label="发送按钮缩放")
    val trigger=if(!canPick)Modifier else Modifier
        .onGloballyPositioned {coords=it}
        .semantics {onLongClick(uiString(R.string.chat_queue_select)){picker.open(actions.draft,false);true}}
        .pointerInput(picker,waiting){
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                picker.busyPress=waiting
                try{
                    val released=withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis){
                        waitForUpOrCancellation(PointerEventPass.Initial)
                        true
                    }
                    if(released!=null)return@awaitEachGesture
                    val captured=latest?.draft ?: return@awaitEachGesture
                    picker.open(captured,true)
                    while(true){
                        val event=awaitPointerEvent(PointerEventPass.Initial)
                        val finger=event.changes.singleOrNull()?.takeIf {it.id==down.id}
                        event.changes.forEach {it.consume()}
                        if(finger==null || !picker.visible)break
                        val origin=coords?.takeIf {it.isAttached} ?: break
                        picker.move(origin.localToScreen(finger.position))
                        if(!finger.pressed){
                            latest?.let {picker.finish(it,picker.selected)}
                            break
                        }
                    }
                }finally{
                    picker.busyPress=false
                    if(picker.dragging)picker.close()
                }
            }
        }
    Box(trigger.graphicsLayer {scaleX=scale.value;scaleY=scale.value}){
        WorkbenchIcon("send",label,enabled,prominent=true){
            if(waiting && picker!=null)picker.open(latest?.draft,false) else send()
        }
    }
}

@Composable internal fun PromptDock(content:@Composable ()->Unit){
    val actions=LocalPromptActions.current
    if(actions==null){content();return}
    val queue=actions.queue
    val touch=LocalTouch.current
    val dismissInput=rememberDismissChatInput()
    val picker=remember(queue,touch,dismissInput){PromptPicker(queue,touch,dismissInput)}
    val scroll=rememberScrollState()
    val editing=picker.editing
    val summary=remember(queue){MutableTransitionState(queue.waiting.isNotEmpty())}
    summary.targetState=editing==null && queue.waiting.isNotEmpty()
    val active=LocalPanelActive.current
    DisposableEffect(picker,active){onDispose {picker.close()}}
    val density=LocalDensity.current
    var width by remember {mutableIntStateOf(0)}
    var dockHeight by remember {mutableIntStateOf(0)}
    var height by remember {mutableIntStateOf(0)}
    var space by remember {mutableIntStateOf(0)}
    Box(Modifier.fillMaxWidth().onGloballyPositioned {
        width=it.size.width
        dockHeight=it.size.height
        space=it.positionInWindow().y.toInt()
    }){
        Column(Modifier.fillMaxWidth()){
            AnimatedVisibility(summary,
                enter=expandVertically(tween(190),Alignment.Bottom)+fadeIn(tween(140)),
                exit=shrinkVertically(tween(165),Alignment.Bottom)+fadeOut(tween(90))){
                // Keep the last real summary while shrinking after the last dispatch.
                var last by remember {mutableStateOf("" to "")}
                val head=queue.waiting.firstOrNull()
                val summaryText=if(head==null)last else {
                    val label=if(queue.paused)uiString(R.string.chat_queue_paused) else uiString(R.string.chat_queue_waiting)
                    (label+" · "+queue.waiting.size to head.label).also {SideEffect {last=it}}
                }
                val opacity=animateFloatAsState(if(picker.dragging)0f else 1f,tween(130,
                    delayMillis=if(picker.dragging)0 else 120),label="队列摘要")
                Surface(Modifier.graphicsLayer {alpha=opacity.value}.padding(bottom=6.dp).fillMaxWidth(),shape=ComposerShape,
                    color=MaterialTheme.colorScheme.surfaceContainerHigh,shadowElevation=2.dp){
                    Row(Modifier.clickable(enabled=editing==null){picker.open(null,false)}.padding(start=14.dp,end=4.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Glyph("queue",17,uiString(R.string.chat_queue_title))
                        AnimatedContent(summaryText,Modifier.weight(1f),transitionSpec={
                            (fadeIn(tween(150,60))+slideInVertically(tween(220)){it/3}) togetherWith
                                (fadeOut(tween(105))+slideOutVertically(tween(150)){-it/3})
                        },label="队列切换"){(label,request)->
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                Text(label,style=chatLabel())
                                Text(request,Modifier.weight(1f),maxLines=1,style=chatLabel(),
                                    color=MaterialTheme.colorScheme.onSurfaceVariant,overflow=TextOverflow.Ellipsis)
                            }
                        }
                        ChatSwap(queue.paused,align=Alignment.Center){paused->
                            ActionIcon(if(paused)"play" else "pause",if(paused)uiString(R.string.chat_queue_resume) else uiString(R.string.chat_queue_pause)){
                                queue.paused=!paused
                            }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().onGloballyPositioned {height=it.size.height}){
                // Keep IME-driven layout in the activity. The floating list
                // never owns keyboard focus or mutates the conversation draft.
                AnimatedContent(editing,contentAlignment=Alignment.BottomCenter,transitionSpec={
                    (fadeIn(tween(130,100))+slideInVertically(tween(200)){ -it/10 }) togetherWith
                        (fadeOut(tween(90))+slideOutVertically(tween(120)){it/10}) using
                        SizeTransform(clip=false){_,_->tween(195)}
                },label="队列编辑器"){item->
                    if(item==null)CompositionLocalProvider(LocalPicker provides picker){content()}
                    else QueueEditor(item,actions,{picker.editing=null},picker::close)
                }
            }
        }
        BackHandler(active && picker.visible){if(editing!=null)picker.editing=null else picker.close()}
        val shown=remember(picker){MutableTransitionState(false)}
        shown.targetState=picker.visible && editing==null && (picker.entry!=null || summary.currentState)
        if(shown.currentState || shown.targetState || !shown.isIdle){
            // The lower part of the non-focusable popup is transparent. It lets
            // the draft travel all the way from the editor without clipping.
            val tail=remember(picker.entry){if(picker.heldOpen)height else 0}
            val managing=picker.entry==null
            val top=if(managing)space else remember(picker.entry){if(picker.heldOpen)space+dockHeight-height else space}
            val provider=remember(managing,if(managing)0 else top,tail){object:PopupPositionProvider{
                override fun calculatePosition(anchorBounds:IntRect,windowSize:IntSize,layoutDirection:LayoutDirection,
                    popupContentSize:IntSize)=IntOffset(anchorBounds.center.x-popupContentSize.width/2,
                    ((if(managing)anchorBounds.top else top+tail)-popupContentSize.height).coerceAtLeast(0))
            }}
            Popup(provider,onDismissRequest={if(!picker.dragging && picker.editing==null)picker.close()},
                properties=PopupProperties(focusable=false,dismissOnClickOutside=!picker.dragging)){
                val bounds=Modifier.width(with(density){width.toDp()})
                val hint=if(picker.heldOpen)with(density){17.sp.toDp()+23.dp} else 0.dp
                val limit=with(density){top.toDp()-32.dp-hint}.coerceIn(66.dp,340.dp)
                val pivot=TransformOrigin(.5f,1f)
                val enter=if(managing)fadeIn(tween(170))+slideInVertically(panelSpring()){it/8}+
                    scaleIn(panelSpring(),.94f,pivot) else fadeIn(tween(95))
                val exit=if(managing)fadeOut(tween(165))+slideOutVertically(tween(190)){it/8}+scaleOut(tween(190),.96f,pivot)
                    else fadeOut(tween(145,delayMillis=160))
                AnimatedVisibility(shown,enter=enter,exit=exit){
                    if(managing)QueueManager(queue,scroll,bounds,limit,picker::close){picker.editing=it}
                    else QueuePanel(picker,bounds,limit,hint,with(density){tail.toDp()},(picker.originY-top).coerceIn(0f,tail.toFloat()),actions)
                }
            }
        }
    }
}

internal val queuePitch=48.dp
internal val queueInset=9.dp

@Composable private fun AnimatedVisibilityScope.QueuePanel(picker:PromptPicker,
    modifier:Modifier,maxHeight:Dp,hint:Dp,tail:Dp,sourceY:Float,actions:PromptActions){
    val colors=MaterialTheme.colorScheme
    val draft=picker.entry ?: return
    val rows=picker.rows
    val count=rows.size+1
    val height=minOf(maxHeight,queuePitch*count+queueInset*2)
    val scroll=rememberScrollState(Int.MAX_VALUE)
    val edge=with(LocalDensity.current){24.dp.toPx()}
    val flight=transition.animateFloat(transitionSpec={tween(305,easing=FastOutSlowInEasing)},label="草稿飞入"){
        if(it==EnterExitState.Visible || (it==EnterExitState.PostExit && picker.dropped))1f else 0f
    }
    val panel=transition.animateFloat(transitionSpec={tween(200,delayMillis=if(targetState==EnterExitState.PostExit && picker.dropped)90 else 0)},label="队列收展"){
        if(it==EnterExitState.Visible)1f else 0f
    }
    val gap=if(picker.selected>=0)picker.selected else rows.size
    val position=animateFloatAsState(gap.toFloat(),spring(.85f,600f),label="草稿位置")
    val cursor=animateFloatAsState(if(picker.selected>=0)1f else 0f,tween(115),label="插入光标")
    LaunchedEffect(picker.dragging){
        if(!picker.dragging)return@LaunchedEffect
        snapshotFlow {picker.pointer}.collect {point->
            val view=picker.viewport ?: return@collect
            if(!point.isSpecified || !view.isAttached || !view.containsPoint(point))return@collect
            val y=view.screenToLocal(point).y
            val speed=when {
                y<edge->(y-edge)*8f
                y>view.size.height-edge->(y-view.size.height+edge)*8f
                else->return@collect
            }
            var then=withFrameNanos {it}
            while(picker.dragging && point==picker.pointer){
                val now=withFrameNanos {it}
                if(point!=picker.pointer || scroll.dispatchRawDelta(speed*((now-then)/1e9f).coerceAtMost(.04f))==0f)break
                then=now
                picker.move(point)
            }
        }
    }
    Box(modifier.height(height+8.dp+tail+hint)){
        if(picker.heldOpen)Box(Modifier.align(Alignment.TopCenter).graphicsLayer {
            alpha=panel.value
            translationY=(1f-panel.value)*8.dp.toPx()
        }){
            val selected=picker.selected
            ComposerGestureHint(if(selected<0)uiString(R.string.chat_queue_hint) else uiString(R.string.chat_queue_insert, selected+1))
        }
        Surface(Modifier.fillMaxWidth().offset(y=hint).height(height).graphicsLayer {
            val p=panel.value
            transformOrigin=TransformOrigin(.82f,1f)
            scaleX=.96f+.04f*p
            scaleY=.84f+.16f*p
            alpha=p
            translationY=10.dp.toPx()*(1f-p)
        },shape=ComposerShape,color=colors.surfaceContainerHigh,
            border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.32f)),shadowElevation=5.dp){
            Box(Modifier.padding(queueInset).onGloballyPositioned {picker.viewport=it}.verticalScroll(scroll)){
                Box(Modifier.fillMaxWidth().height(queuePitch*count)){
                    rows.forEachIndexed {i,item->
                        val shift=animateFloatAsState(if(i>=gap)1f else 0f,spring(.85f,600f),label="请求让位")
                        RequestBubble(item,Modifier.offset {IntOffset(0,((i+shift.value)*queuePitch.toPx()).roundToInt())})
                    }
                    // Hit areas never follow the moving rows. A stationary
                    // finger always names the same insertion index.
                    for(i in 0..rows.size){
                        Box(Modifier.fillMaxWidth().offset(y=queuePitch*i).height(queuePitch)
                            .testTag("queue-slot-$i").onGloballyPositioned {picker.slots[i]=it}
                            .clickable(enabled=picker.visible && !picker.heldOpen,
                                onClickLabel=uiString(R.string.chat_queue_item, i+1)){picker.finish(actions,i)})
                    }
                }
            }
        }
        val accent=colors.primary
        RequestBubble(draft,Modifier.offset(y=hint).padding(horizontal=queueInset).graphicsLayer {
            val p=flight.value
            val start=if(tail>0.dp)(height+8.dp).toPx()+sourceY-queuePitch.toPx()/2 else height.toPx()-queuePitch.toPx()
            val y=queueInset.toPx()+position.value*queuePitch.toPx()-scroll.value
            val end=y.coerceIn(queueInset.toPx(),(height-queueInset-queuePitch).toPx().coerceAtLeast(queueInset.toPx()))
            val lift=maxOf(4*p*(1f-p),kotlin.math.abs(position.value-gap).coerceAtMost(1f))
            translationY=lerp(start,end,p)
            translationX=9.dp.toPx()*lift
            scaleX=.96f+.04f*p-.035f*lift
            scaleY=.80f+.20f*p
            alpha=(p*3f).coerceIn(0f,1f)
        }.padding(vertical=3.dp).graphicsLayer {
            val p=flight.value
            val moving=kotlin.math.abs(position.value-gap).coerceAtMost(1f)
            shape=RoundedCornerShape(21.dp)
            shadowElevation=9.dp.toPx()*maxOf(4*p*(1f-p),moving)
        }.drawWithContent {
            drawContent()
            val amount=cursor.value
            val x=7.dp.toPx()
            val length=10.dp.toPx()*amount
            drawLine(accent,Offset(x,center.y-length),Offset(x,center.y+length),
                strokeWidth=2.5.dp.toPx(),cap=StrokeCap.Round,alpha=amount)
        },flying=true)
    }
}

@Composable internal fun RequestBubble(item:PendingPrompt,modifier:Modifier,flying:Boolean=false,
    controls:@Composable RowScope.()->Unit={}){
    val line=if(flying)modifier.height(queuePitch-6.dp) else modifier.height(queuePitch).padding(vertical=3.dp)
    Row(line.fillMaxWidth()
        .background(MaterialTheme.colorScheme.surface,RoundedCornerShape(21.dp))
        .padding(start=16.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically){
        Text(remember(item){item.label.replace('\n',' ')},Modifier.weight(1f).padding(end=8.dp),
            style=chatBody(),maxLines=1,overflow=TextOverflow.Ellipsis)
        controls()
    }
}
