package com.alky.aide

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import top.yukonga.miuix.kmp.basic.IconButton

@Composable internal fun phoneDisplayLabel(session:PhoneDisplaySession):String {
    val prompt by session.prompt.collectAsState()
    val manual by session.manual.collectAsState()
    val ready by session.canResume.collectAsState()
    val paused by session.paused.collectAsState()
    return when {
        prompt!=null->uiString(R.string.chat_phone_pending)
        manual->if(ready)uiString(R.string.chat_phone_manual) else uiString(R.string.chat_phone_taking)
        paused!=null->uiString(R.string.chat_paused)
        else->uiString(R.string.chat_executing)
    }
}

// Collapsed cards have no frame subscription. They can still signal a pending approval.
@Composable internal fun PhonePreviewSummary(session:PhoneDisplaySession,modifier:Modifier){
    val status by session.status.collectAsState()
    val paused by session.paused.collectAsState()
    val prompt by session.prompt.collectAsState()
    val colors=MaterialTheme.colorScheme
    Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Text(prompt ?: paused ?: chatLabel(status).ifBlank {uiString(R.string.chat_phone_preparing)},Modifier.weight(1f),
            style=chatLabel(),color=colors.onSurfaceVariant,maxLines=3,overflow=TextOverflow.Ellipsis)
        Row(Modifier.background(colors.primary.copy(alpha=.08f),RoundedCornerShape(14.dp))
            .padding(horizontal=11.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(5.dp)){
            Glyph("expand",14,tint=colors.primary)
            Text(if(prompt==null)uiString(R.string.chat_phone_live) else uiString(R.string.chat_phone_request),style=chatLabel(),color=colors.primary)
        }
    }
}

@Composable internal fun PhonePreview(session:PhoneDisplaySession,output:String,expanded:Boolean,modifier:Modifier){
    val prompt by session.prompt.collectAsState()
    val paused by session.paused.collectAsState()
    val manual by session.manual.collectAsState()
    val ready by session.canResume.collectAsState()
    val status by session.status.collectAsState()
    var logs by remember(session,prompt,manual){mutableStateOf(false)}
    var inspect by remember(session,prompt){mutableStateOf(false)}
    var displayedWindow by remember(session){mutableStateOf<Int?>(null)}
    val active=expanded && LocalPanelActive.current
    val touch=LocalTouch.current
    val colors=MaterialTheme.colorScheme
    val question=prompt
    val enabled=active && PhoneDisplayControl.session.value===session
    PhonePreviewArea(session,enabled,modifier){zoom->
        val inset=if(zoom==null)0.dp else 48.dp
        if(question!=null){
            key(question){
                PanelSwap(inspect,Modifier.fillMaxWidth().weight(1f),fixedSize=true){showFrame->
                    if(showFrame)PhoneFrame(session,enabled && inspect,false,zoom)
                    else Column(Modifier.fillMaxWidth().padding(start=inset).verticalScroll(rememberScrollState())){
                        Text(uiString(R.string.chat_phone_confirm),style=chatLabel(),color=colors.primary)
                        Text(question,Modifier.semantics {liveRegion=LiveRegionMode.Polite},style=chatBody(),color=colors.onSurface)
                    }
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    ActionIcon("stop",uiString(R.string.chat_phone_stop),enabled){session.stop()}
                    if(!inspect)ActionIcon("device",uiString(R.string.chat_phone_check),enabled){inspect=true}
                    Spacer(Modifier.weight(1f))
                    if(inspect)WorkbenchButton({inspect=false},enabled=enabled){Text(uiString(R.string.chat_phone_back))}
                    else {
                        WorkbenchButton({session.approve(false,question)},enabled=enabled){Text(uiString(R.string.chat_reject))}
                        WorkbenchButton({session.approve(true,question)},enabled=enabled,emphasis=WorkbenchEmphasis.Primary){Text(uiString(R.string.chat_phone_once))}
                    }
                }
            }
        }else{
            PanelSwap(logs,Modifier.fillMaxWidth().weight(1f),fixedSize=true){showLog->
                if(showLog)FollowingLog(output,Modifier.fillMaxSize().padding(start=inset))
                else PhoneFrame(session,enabled && !logs,manual && ready,zoom){displayedWindow=it}
            }
            val note=when{
                manual && ready && !logs && displayedWindow!=null->chatLabel(status)+" · "+uiString(R.string.chat_overlay_manual)
                manual->chatLabel(status)
                paused!=null->paused.orEmpty()
                else->chatLabel(status)
            }
            if(note.isNotBlank())Text(note,style=chatLabel(),color=colors.onSurfaceVariant,
                maxLines=if(paused==null)1 else 2,overflow=TextOverflow.Ellipsis)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                ActionIcon(if(logs)"device" else "term",if(logs)uiString(R.string.chat_phone_back_live) else uiString(R.string.chat_phone_log),enabled){
                    touch?.play(TouchCue.Detent);logs=!logs
                }
                if(manual)key(displayedWindow){
                    val window=displayedWindow
                    ActionIcon("back",uiString(R.string.chat_phone_back_action),enabled && ready && !logs && window!=null){
                        if(window!=null && session.windowToken==window)session.back()
                    }
                }
                ActionIcon("stop",uiString(R.string.chat_phone_stop),enabled){session.stop()}
                Spacer(Modifier.weight(1f))
                if(!manual)WorkbenchButton({touch?.play(TouchCue.On);session.takeover()},enabled=enabled,
                    emphasis=if(paused==null)WorkbenchEmphasis.Secondary else WorkbenchEmphasis.Quiet){Text(uiString(R.string.chat_phone_take),style=chatLabel())}
                if(manual || paused!=null)WorkbenchButton({touch?.play(TouchCue.Off);session.resume()},enabled=enabled && ready,
                    emphasis=WorkbenchEmphasis.Primary){Text(uiString(R.string.chat_continue),style=chatLabel())}
            }
        }
    }
}

/** Permission is optional. Returning from Settings must never open a floating window by itself. */
@Composable private fun floatingPreviewAction(session:PhoneDisplaySession):()->Unit {
    val context=LocalContext.current
    val touch=LocalTouch.current
    fun hint(text:String)=Toast.makeText(context,text,Toast.LENGTH_SHORT).show()
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(PhoneDisplayControl.session.value===session && !session.floating.value){
            hint(if(phoneOverlayAllowed(context))uiString(R.string.chat_overlay_allowed) else uiString(R.string.chat_overlay_denied))
        }
    }
    return {
        if(PhoneDisplayControl.session.value===session){
            when {
                session.floating.value->{touch?.play(TouchCue.Close);session.hideFloating()}
                phoneOverlayAllowed(context)->{touch?.play(TouchCue.Open);session.showFloating()}
                else->if(!openPhoneOverlaySettings(context){permission.launch(it)}){
                    hint(uiString(R.string.chat_overlay_settings))
                }
            }
        }
    }
}

@Composable private fun FloatingPreviewButton(session:PhoneDisplaySession,enabled:Boolean,toggle:()->Unit){
    val floating by session.floating.collectAsState()
    val label=if(floating)uiString(R.string.chat_overlay_close) else uiString(R.string.chat_overlay_open)
    val colors=MaterialTheme.colorScheme
    val tint by androidx.compose.animation.animateColorAsState(
        if(floating)colors.primary else colors.onSurface.copy(alpha=if(enabled)1f else .38f),label="悬浮窗状态")
    IconHint(label,enabled){
        IconButton(onClick=toggle,enabled=enabled,minWidth=48.dp,minHeight=48.dp,
            modifier=Modifier.semantics {contentDescription=label;if(!enabled)disabled()}){
            Box(Modifier.size(20.dp,16.dp).border(1.6.dp,tint,RoundedCornerShape(3.dp)).padding(3.dp),
                contentAlignment=Alignment.BottomEnd){
                Spacer(Modifier.size(8.dp,6.dp).background(tint,RoundedCornerShape(1.dp)))
            }
        }
    }
}

/** Move the controls and frame together. The card keeps its bounds but no collector or input node. */
@Composable private fun PhonePreviewArea(session:PhoneDisplaySession,enabled:Boolean,modifier:Modifier,
    content:@Composable ColumnScope.((()->Unit)?)->Unit){
    var large by remember(session,enabled){mutableStateOf(false)}
    val touch=LocalTouch.current
    val toggle=floatingPreviewAction(session)
    if(!large){
        Box(modifier){
            Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(4.dp)){
                content {if(enabled){touch?.play(TouchCue.Open);large=true}}
            }
            FloatingPreviewButton(session,enabled,toggle)
        }
        return
    }
    Spacer(modifier)
    val close={touch?.play(TouchCue.Close);large=false}
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,
        dismissOnClickOutside=false,decorFitsSystemWindows=false)){
        MiuixPanelStyle {
            val colors=MaterialTheme.colorScheme
            Column(Modifier.fillMaxSize().background(colors.surface).windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal=WorkbenchGap,vertical=4.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Glyph("device",20,tint=colors.primary)
                    Text(uiString(R.string.chat_virtual),Modifier.weight(1f).padding(horizontal=WorkbenchGap),
                        style=MaterialTheme.typography.titleMedium,color=colors.onSurface)
                    Text(phoneDisplayLabel(session),style=chatLabel(),color=colors.primary)
                    FloatingPreviewButton(session,enabled,toggle)
                    ActionIcon("close",uiString(R.string.chat_preview_close),onClick=close)
                }
                content(null)
            }
        }
    }
}

@Composable private fun PhoneFrame(session:PhoneDisplaySession,active:Boolean,manual:Boolean,
    zoom:(()->Unit)?,onWindow:(Int?)->Unit={}){
    val report by rememberUpdatedState(onWindow)
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var visible by remember(session){mutableStateOf(false)}
    val observing=active && LocalPanelActive.current && visible
    val frame by produceState<Bitmap?>(null,session,lifecycle,observing){
        if(!observing){value=null;return@produceState}
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            try {session.frame.collect {value=it}}
            finally {value=null}
        }
    }
    val colors=MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().onGloballyPositioned {visible=it.isAttached && !it.boundsInWindow().isEmpty}
        .clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerHigh),contentAlignment=Alignment.Center){
        val current=frame?.takeUnless {it.isRecycled}
        // A render can lag a capture. A stale image must never inherit a newer window's input target.
        val window=remember(session,current){
            session.windowToken.takeIf {current!=null && session.frame.value===current}
        }
        DisposableEffect(session,window){
            report(window)
            onDispose {report(null)}
        }
        // Keep the enlarge button in the gutter, outside the touchable screen even on narrow cards.
        Box(Modifier.fillMaxSize().padding(horizontal=if(zoom==null)0.dp else 48.dp),contentAlignment=Alignment.Center){
            if(current!=null){
                key(session){
                    PhoneFrameSurface(current,manual && observing,window){x,y,endX,endY->
                        if(PhoneDisplayControl.session.value===session && session.manual.value &&
                            session.prompt.value==null && session.frame.value!=null && window!=null &&
                            session.windowToken==window)session.gesture(x,y,endX,endY)
                    }
                }
            }else Text(uiString(R.string.chat_preview_wait),style=chatLabel(),color=colors.onSurfaceVariant)
        }
        if(zoom!=null)Box(Modifier.align(Alignment.TopEnd)){
            ActionIcon("expand",uiString(R.string.chat_preview_zoom),active,zoom)
        }
    }
}

/** Bind gestures to the image, never to the gutters. A new frame must not interrupt a drag. */
@Composable internal fun PhoneFrameSurface(bitmap:Bitmap,manual:Boolean,window:Int?,send:(Float,Float,Float,Float)->Unit){
    val action by rememberUpdatedState(send)
    val control=if(manual && window!=null)Modifier.pointerInput(bitmap.width,bitmap.height,window){
        trackPhoneGestures {x,y,endX,endY->action(x,y,endX,endY)}
    }else Modifier
    Image(remember(bitmap){bitmap.asImageBitmap()},
        if(manual)uiString(R.string.chat_preview_manual) else uiString(R.string.chat_preview_live),
        Modifier.aspectRatio(bitmap.width.toFloat()/bitmap.height,matchHeightConstraintsFirst=true).then(control))
}

/** A single finger, one completed gesture. Never replay a cancelled drag as a tap. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.trackPhoneGestures(
    send:(Float,Float,Float,Float)->Unit
){
    awaitEachGesture {
        val down=awaitFirstDown()
        val bounds=size
        fun inside(p:Offset)=p.x>=0 && p.y>=0 && p.x<bounds.width && p.y<bounds.height
        val start=down.position
        if(!inside(start))return@awaitEachGesture
        down.consume()
        var moved=false
        while(true){
            val change=awaitPointerEvent().changes.singleOrNull() ?: break
            val end=change.position
            if(change.id!=down.id || change.isConsumed || size!=bounds || !inside(end))break
            change.consume()
            val drag=(end-start).getDistance()>viewConfiguration.touchSlop
            if(!change.pressed){
                if(!drag && (moved || change.uptimeMillis-down.uptimeMillis>=viewConfiguration.longPressTimeoutMillis))break
                val last=if(drag)end else start
                send(start.x/bounds.width,start.y/bounds.height,last.x/bounds.width,last.y/bounds.height)
                break
            }
            moved=moved || drag
        }
    }
}
