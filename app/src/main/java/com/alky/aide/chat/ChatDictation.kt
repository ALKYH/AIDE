package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

// Scope the launcher to the active composer, including a folded draft. The
// question editor and settings use the ordinary tap-to-dictate button.
internal val LocalChatDictation=compositionLocalOf<(() -> Unit)?> {null}

@Composable internal fun ChatDictation(draft:SpeechDraft,owner:Any?,active:Boolean,content:@Composable ()->Unit){
    val launch=if(active)rememberSpeechLauncher(draft,owner) else null
    CompositionLocalProvider(LocalChatDictation provides launch,content=content)
}

@Composable internal fun DictationKey(onVoice:()->Unit){
    val launch by rememberUpdatedState(onVoice)
    val touch=LocalTouch.current
    var pressing by remember {mutableStateOf(false)}
    var tap by remember {mutableIntStateOf(0)}
    var hint by remember {mutableStateOf(false)}
    LaunchedEffect(pressing,tap){
        if(pressing){
            delay(115)
            hint=true
        }else if(tap>0){
            hint=true
            delay(1550)
            hint=false
            tap=0
        }else hint=false
    }
    val scale=androidx.compose.animation.core.animateFloatAsState(if(pressing).91f else 1f,panelSpring(),label="语音按压")
    Box(Modifier.semantics(mergeDescendants=true){
        onLongClick(uiString(R.string.chat_speech)){launch();true}
    }.pointerInput(touch){
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            tap=0
            pressing=true
            try{
                val finished=withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis){
                    waitForUpOrCancellation(PointerEventPass.Initial)
                    true
                }
                if(finished==null){
                    pressing=false
                    hint=false
                    touch?.play(TouchCue.Open)
                    launch()
                    // Swallow this pointer's up so it cannot click through to
                    // a send button if the recognition result arrives quickly.
                    do {
                        val event=awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach {it.consume()}
                    }while(event.changes.any {it.pressed})
                }
            }finally{pressing=false}
        }
    },contentAlignment=Alignment.Center){
        Box(Modifier.graphicsLayer {scaleX=scale.value;scaleY=scale.value}){
            WorkbenchIcon("mic",uiString(R.string.chat_hold_voice),true,prominent=true){tap++}
        }
        val shown=remember {androidx.compose.animation.core.MutableTransitionState(false)}
        shown.targetState=hint
        if(shown.currentState || shown.targetState || !shown.isIdle){
            val dy=with(androidx.compose.ui.platform.LocalDensity.current){(-44).dp.roundToPx()}
            Popup(Alignment.TopEnd,IntOffset(0,dy),properties=PopupProperties(focusable=false,dismissOnClickOutside=false)){
                AnimatedVisibility(shown,enter=fadeIn(tween(95))+slideInVertically(panelSpring()){it/4},
                    exit=fadeOut(tween(100))){
                    ComposerGestureHint(if(pressing)uiString(R.string.chat_voice_hint_hold) else uiString(R.string.chat_voice_hint))
                }
            }
        }
    }
}

@Composable internal fun ComposerGestureHint(label:String){
    val colors=MaterialTheme.colorScheme
    Surface(shape=RoundedCornerShape(18.dp),color=colors.inverseSurface,
        contentColor=colors.inverseOnSurface,shadowElevation=2.dp){
        Text(label,Modifier.semantics {liveRegion=LiveRegionMode.Polite}.padding(horizontal=13.dp,vertical=7.dp),
            style=chatLabel(),maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
