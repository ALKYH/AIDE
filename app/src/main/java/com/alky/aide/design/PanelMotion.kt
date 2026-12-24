package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import top.yukonga.miuix.kmp.anim.DecelerateEasing
import top.yukonga.miuix.kmp.anim.folmeSpring

// Miuix sheet settling and dialog dismissal specs from the pinned UI library.
internal fun <T> panelSpring():FiniteAnimationSpec<T> = folmeSpring(damping=.9f,response=.38f)
internal fun <T> panelDismiss():FiniteAnimationSpec<T> = tween(260,easing=DecelerateEasing(1.5f))

internal fun Modifier.blockExitingPanel():Modifier = clearAndSetSemantics {}.pointerInput(Unit){
    awaitPointerEventScope {while(true)awaitPointerEvent(PointerEventPass.Initial).changes.forEach {it.consume()}}
}

internal val LocalPanelActive=compositionLocalOf {true}

// Hidden pages have no placement, accessibility tree or active page terminal.
@Composable private fun ParkablePage(visible:Boolean,content:@Composable ()->Unit){
    val placement=if(visible)Modifier else Modifier.clearAndSetSemantics {}.layout {_,_->layout(0,0){}}
    Box(placement){
        CompositionLocalProvider(LocalPanelActive provides visible,content=content)
    }
}

// Keep a recently read, idle chat for quick round trips. Never park a running
// session, an open workspace assistant, or a page that has not been visited.
@Composable internal fun <T:Any> MainPage(target:T,settingsTarget:T,keepSettingsIndex:Boolean,
    chatTarget:T?=null,keepIdleChat:Boolean=false,content:@Composable (T)->Unit){
    var visitedSettings by remember {mutableStateOf(false)}
    val chatVisible=target==chatTarget
    var warmChat by remember(chatTarget){mutableStateOf(false)}
    LaunchedEffect(chatVisible,keepIdleChat){
        if(!keepIdleChat)warmChat=false
        else if(chatVisible)warmChat=true
        else if(warmChat){
            kotlinx.coroutines.delay(12_000)
            warmChat=false
        }
    }
    val first=remember {target}
    var switched by remember {mutableStateOf(false)}
    SideEffect {
        if(target==settingsTarget)visitedSettings=true
        if(target!=first)switched=true
    }
    val enter=remember(target){Animatable(if(switched || target!=first)0f else 1f)}
    LaunchedEffect(enter){if(enter.value!=1f)enter.animateTo(1f,tween(185,easing=DecelerateEasing(1.5f)))}
    Box(Modifier.fillMaxSize().graphicsLayer {
        // A brief entrance tint does not need a viewport-sized alpha texture.
        compositingStrategy=androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
        alpha=.72f+.28f*enter.value
        translationY=(1f-enter.value)*6.dp.toPx()
    }){
        if(target!=settingsTarget && !chatVisible)key(target){content(target)}
        if(chatTarget!=null && (chatVisible || (warmChat && keepIdleChat))){
            ParkablePage(chatVisible){content(chatTarget)}
        }
        val visible=target==settingsTarget
        if(visible || (visitedSettings && keepSettingsIndex)){
            ParkablePage(visible){content(settingsTarget)}
        }
    }
}

@Composable internal fun <T> PanelSwap(target:T,modifier:Modifier=Modifier,direction:(T,T)->Int={_,_->0},
    immediate:Boolean=false,fixedSize:Boolean=false,content:@Composable (T)->Unit){
    val rtl=if(LocalLayoutDirection.current==LayoutDirection.Rtl)-1 else 1
    AnimatedContent(targetState=target,modifier=modifier.clipToBounds(),transitionSpec={
        val sign=direction(initialState,targetState)*rtl
        if(immediate)(EnterTransition.None togetherWith ExitTransition.None).using(null)
        else {
            val enter=if(sign==0)fadeIn(panelSpring()) else fadeIn(panelSpring())+slideInHorizontally(panelSpring()){sign*it/6}
            val exit=if(sign==0)fadeOut(panelDismiss()) else fadeOut(panelDismiss())+slideOutHorizontally(panelDismiss()){-sign*it/12}
            (enter togetherWith exit).apply {targetContentZIndex=1f}
                .using(if(fixedSize)null else SizeTransform {_,_->panelSpring()})
        }
    },label="面板切换"){shown->
        CompositionLocalProvider(LocalPanelActive provides (LocalPanelActive.current && shown==target)){
            Box(if(shown==target)Modifier else Modifier.blockExitingPanel()){content(shown)}
        }
    }
}

@Composable internal fun PanelExpansion(open:Boolean,content:@Composable ()->Unit){
    AnimatedVisibility(visible=open,
        enter=expandVertically(panelSpring(),expandFrom=androidx.compose.ui.Alignment.Top)+fadeIn(panelSpring()),
        exit=shrinkVertically(panelDismiss(),shrinkTowards=androidx.compose.ui.Alignment.Top)+fadeOut(panelDismiss())){
        Box(if(open)Modifier else Modifier.blockExitingPanel()){content()}
    }
}

// Keep the request payload and its composition until WindowDialog finishes its actual exit.
internal class DialogVisibility(val visible:Boolean,val finished:()->Unit,val afterExit:((()->Unit)->Unit))
internal val LocalDialogVisibility=compositionLocalOf<DialogVisibility?> {null}

@Composable internal fun <T:Any> DialogRequest(request:T?,content:@Composable (T)->Unit){
    var retained by remember {mutableStateOf<T?>(null)}
    var pendingNavigation by remember {mutableStateOf<(() -> Unit)?>(null)}
    val latest by rememberUpdatedState(request)
    val payload=request ?: retained ?: return
    SideEffect {if(request!=null)retained=request}
    CompositionLocalProvider(LocalDialogVisibility provides DialogVisibility(request!=null,{
        if(latest==null){
            retained=null
            val navigate=pendingNavigation
            pendingNavigation=null
            navigate?.invoke()
        }
    },{pendingNavigation=it})){
        content(payload)
    }
}

@Composable internal fun DialogWhen(visible:Boolean,content:@Composable ()->Unit){
    DialogRequest(Unit.takeIf {visible}){content()}
}
