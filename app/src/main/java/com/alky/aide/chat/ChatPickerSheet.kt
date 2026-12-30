package com.alky.aide

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowBottomSheet

@Composable internal fun ChatPickerSheet(
    show:Boolean,title:String,close:()->Unit,onDismissFinished:()->Unit={},
    content:@Composable ColumnScope.()->Unit
){
    WindowBottomSheet(show=show,title=title,onDismissRequest=close,onDismissFinished=onDismissFinished,
        endAction={ActionIcon("close",uiString(R.string.chat_close_sheet, title),onClick=close)},insideMargin=DpSize(16.dp,WorkbenchGap)){
        // Haptics must run on the modal window’s focused view.
        val settings=LocalReviewGate.current?.settings
        val body:@Composable ()->Unit={MiuixPanelStyle {
            Column(Modifier.fillMaxWidth().navigationBarsPadding()
                .heightIn(max=LocalConfiguration.current.screenHeightDp.dp*.58f)
                .verticalScroll(rememberScrollState()).padding(bottom=WorkbenchGap),
                verticalArrangement=Arrangement.spacedBy(WorkbenchGap),content=content)
        }}
        if(settings!=null)AideHapticProvider(settings,body) else body()
    }
}

@Composable internal fun ChatPickerGroup(title:String,content:@Composable ColumnScope.()->Unit){
    val colors=MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth()){
        SmallTitle(title,modifier=Modifier.semantics {heading()},
            insideMargin=PaddingValues(start=WorkbenchGutter,top=6.dp,bottom=6.dp))
        Card(modifier=Modifier.fillMaxWidth().selectableGroup(),cornerRadius=20.dp,
            colors=CardDefaults.defaultColors(color=lerp(colors.surfaceContainer,colors.onSurface,.045f)),content=content)
    }
}

@Composable internal fun ChatPickerRow(title:String,icon:String,selected:Boolean,enabled:Boolean=true,
    summary:String?=null,onSelect:()->Unit){
    val colors=MiuixTheme.colorScheme
    val touch=LocalTouch.current
    val ink=when {
        !enabled->colors.onSurface.copy(alpha=.38f)
        selected->colors.primary
        else->colors.onSurface
    }
    BasicComponent(modifier=Modifier.fillMaxWidth().heightIn(min=50.dp).semantics {this.selected=selected},
        role=Role.RadioButton,enabled=enabled,insideMargin=PaddingValues(horizontal=WorkbenchGutter,vertical=9.dp),
        onClick={if(enabled){if(!selected)touch?.play(TouchCue.Detent);onSelect()}},
        startAction={Box(Modifier.padding(end=12.dp)){Glyph(icon,20,tint=ink)}},
        endActions={
            Box(Modifier.size(24.dp),contentAlignment=Alignment.Center){
                androidx.compose.animation.AnimatedVisibility(selected,enter=fadeIn()+scaleIn(initialScale=.72f),exit=fadeOut()+scaleOut(targetScale=.72f)){
                    Glyph("check",19,tint=ink)
                }
            }
        }){
        Column(Modifier.fillMaxWidth().padding(end=8.dp)){
            Text(title,style=chatBody().copy(fontWeight=FontWeight.Medium),color=ink,
                maxLines=2,overflow=TextOverflow.MiddleEllipsis)
            if(!summary.isNullOrBlank())Text(summary,style=chatLabel(),color=colors.onSurfaceVariantSummary)
        }
    }
}
