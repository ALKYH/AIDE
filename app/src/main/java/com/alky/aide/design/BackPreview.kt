package com.alky.aide

import android.os.Build
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animate
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlin.math.abs

// The sign records the starting edge. Only a completed gesture invokes the existing navigation action.
@Composable internal fun rememberBackPreview(enabled:Boolean=true,onGestureCommit:(()->Unit)?=null,onBack:()->Unit):FloatState {
    val progress=remember {mutableFloatStateOf(0f)}
    val commit by rememberUpdatedState(onBack)
    val gestureCommit by rememberUpdatedState(onGestureCommit)
    val scope=rememberCoroutineScope()
    var reset by remember {mutableStateOf<Job?>(null)}
    val predictive=LocalDisplay.current.predictiveBack && Build.VERSION.SDK_INT>=34
    val active=enabled && LocalPanelActive.current
    if(predictive){
        PredictiveBackHandler(active){events->
            reset?.cancel()
            try {
                events.collect {event->
                    progress.floatValue=event.progress.coerceIn(0f,1f)*(if(event.swipeEdge==BackEventCompat.EDGE_RIGHT)-1f else 1f)
                }
                val finish=gestureCommit
                if(finish!=null && progress.floatValue!=0f){
                    animate(progress.floatValue,if(progress.floatValue<0f)-1f else 1f,animationSpec=panelSpring()){v,_->progress.floatValue=v}
                    finish()
                }else commit()
                progress.floatValue=0f
            } catch(cancel:CancellationException){
                reset=scope.launch {
                    animate(progress.floatValue,0f,animationSpec=panelSpring()){v,_->progress.floatValue=v}
                }
                throw cancel
            }
        }
    } else BackHandler(active){commit()}
    return progress
}

internal fun Modifier.backPreview(progress:FloatState)=graphicsLayer {
    val p=progress.floatValue
    val amount=abs(p)
    translationX=size.width*.25f*p
    scaleX=1f-.055f*amount
    scaleY=scaleX
    if(amount>0f){
        shape=RoundedCornerShape((20f*amount).dp)
        clip=true
        shadowElevation=8.dp.toPx()*amount
    }else {clip=false;shadowElevation=0f}
}
