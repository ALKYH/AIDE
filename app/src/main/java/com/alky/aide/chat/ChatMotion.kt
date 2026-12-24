package com.alky.aide

import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/** Only animate discrete UI states, never a changing text stream or a text field's value. */
@Composable internal fun <T> ChatSwap(value:T,modifier:Modifier=Modifier,align:Alignment=Alignment.CenterStart,
    content:@Composable (T)->Unit){
    AnimatedContent(value,modifier,contentAlignment=align,transitionSpec={
        ((fadeIn(tween(155,40))+slideInVertically(tween(240)){it/7}) togetherWith
            (fadeOut(tween(120))+slideOutVertically(tween(165)){-it/8})).apply {
            targetContentZIndex=1f
        }.using(SizeTransform(clip=false){_,_->tween(225)})
    },label="对话状态切换"){shown->
        Box(if(shown==value)Modifier else Modifier.blockExitingPanel()){content(shown)}
    }
}

/** Hold the last value just through its exit and detach immediately afterwards.
 * A restored row is already visible, so scrolling through history doesn't replay it. */
@Composable internal fun <T:Any> ChatSlot(value:T?,content:@Composable (T)->Unit){
    val state=remember {MutableTransitionState(value!=null)}
    state.targetState=value!=null
    if(value==null && state.isIdle)return
    var retained by remember {mutableStateOf(value)}
    if(value!=null)SideEffect {retained=value}
    AnimatedVisibility(state,
        enter=expandVertically(panelSpring(),Alignment.Top)+fadeIn(tween(170))+slideInVertically(tween(215)){it/8},
        exit=shrinkVertically(tween(195),Alignment.Top)+fadeOut(tween(130))+slideOutVertically(tween(175)){-it/8}){
        val shown=value ?: retained
        if(shown!=null)Box(if(value==null)Modifier.blockExitingPanel() else Modifier){content(shown)}
    }
}
