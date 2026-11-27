package com.alky.aide

import android.animation.ValueAnimator
import android.content.Context
import android.icu.text.BreakIterator
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal class ReplyReveal(val thread:String,val offset:Int) {
    val created=SystemClock.uptimeMillis()
    var claimed=false
}
internal val LocalReplyReveal=compositionLocalOf<ReplyReveal?> {null}

@Composable
internal fun AssistantReply(body:String,offset:Int) {
    val view=LocalView.current
    val touch=LocalTouch.current
    val marker=LocalReplyReveal.current?.takeIf {it.offset==offset}
    var end by remember(marker,body){
        val accessibility=view.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val animate=marker!=null && !marker.claimed && SystemClock.uptimeMillis()-marker.created<500 &&
            view.hasWindowFocus() && ValueAnimator.areAnimatorsEnabled() && !accessibility.isTouchExplorationEnabled
        mutableIntStateOf(if(animate)0 else body.length)
    }
    LaunchedEffect(marker,body){
        if(marker==null || end>=body.length)return@LaunchedEffect
        marker.claimed=true
        val chars=BreakIterator.getCharacterInstance().apply {setText(body)}
        val started=SystemClock.uptimeMillis()
        val duration=(body.length*30L).coerceIn(90L,1800L)
        while(end<body.length && view.hasWindowFocus()){
            val elapsed=(SystemClock.uptimeMillis()-started).coerceAtMost(duration)
            val target=(elapsed*body.length/duration).toInt().coerceAtLeast(end+1)
            val next=if(target>=body.length)body.length else chars.following(target-1)
            if((end until next).any { !body[it].isWhitespace() })touch?.play(TouchCue.Type)
            end=next
            delay(30)
        }
        end=body.length
    }
    // Keep final line breaks and a complete accessibility/selection string during the reveal.
    SelectionContainer {
        Text(buildAnnotatedString {
            append(body)
            if(end<body.length)addStyle(SpanStyle(color=Color.Transparent),end,body.length)
        },Modifier.padding(top=7.dp),style=MaterialTheme.typography.bodyLarge)
    }
}
