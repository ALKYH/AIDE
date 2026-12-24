package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp

val WorkbenchGutter = 14.dp
val WorkbenchGap = 8.dp

// Give actions their natural width before measuring a long project or file name.
@Composable fun WorkbenchToolbar(
    leading: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { leading() }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

@Composable fun StudioProjectBar(tab:Int,overlay:Boolean,
    leading:@Composable RowScope.(Boolean)->Unit,trailing:@Composable RowScope.()->Unit,
    terminal:@Composable ()->Unit,gutter:Dp=4.dp,spaciousWidth:Dp=372.dp,project:@Composable ()->Unit){
    BoxWithConstraints(Modifier.fillMaxWidth().height(52.dp).padding(horizontal=gutter)){
        val spacious=maxWidth>=spaciousWidth && !overlay
        // Reserve two scaled characters, the chevron and the button insets.
        val outputWidth=with(LocalDensity.current){maxOf(80.dp,16.sp.toDp()*2+34.dp)}
        val side=when(tab){0,1->96.dp;2->outputWidth;else->48.dp}
        val budget=(maxWidth/2-24.dp).coerceAtLeast(0.dp)
        val clearance by animateDpAsState(minOf(side,budget),top.yukonga.miuix.kmp.anim.folmeSpring(damping=.9f,response=.38f),label="顶栏避让")
        Row(Modifier.align(Alignment.CenterStart).width(clearance).clipToBounds(),verticalAlignment=Alignment.CenterVertically){
            leading(spacious)
        }
        Box(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal=clearance+2.dp),contentAlignment=Alignment.Center){
            project()
        }
        Row(Modifier.align(Alignment.CenterEnd).padding(end=48.dp).width((clearance-48.dp).coerceAtLeast(0.dp)).clipToBounds(),
            horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically){trailing()}
        Box(Modifier.align(Alignment.CenterEnd)){terminal()}
    }
}
