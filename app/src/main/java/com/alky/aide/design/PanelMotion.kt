package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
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

@Composable internal fun <T> PanelSwap(target:T,modifier:Modifier=Modifier,direction:(T,T)->Int={_,_->0},
    immediate:Boolean=false,content:@Composable (T)->Unit){
    val rtl=if(LocalLayoutDirection.current==LayoutDirection.Rtl)-1 else 1
    AnimatedContent(targetState=target,modifier=modifier.clipToBounds(),transitionSpec={
        val sign=direction(initialState,targetState)*rtl
        if(immediate)(EnterTransition.None togetherWith ExitTransition.None).using(null)
        else ((fadeIn(panelSpring())+slideInHorizontally(panelSpring()){sign*it/6}) togetherWith
            (fadeOut(panelDismiss())+slideOutHorizontally(panelDismiss()){-sign*it/12})).apply {
                targetContentZIndex=1f
            }.using(SizeTransform {_,_->panelSpring()})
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
