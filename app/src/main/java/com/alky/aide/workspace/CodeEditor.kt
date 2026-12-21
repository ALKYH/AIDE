package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*

@Composable internal fun ColumnScope.SourceEditor(path:String,source:String,change:(String)->Unit,font:Int,showLines:Boolean,indent:Int,
    jump:SourceIssue?=null,actions:@Composable RowScope.()->Unit={},ask:((Int,Int)->Unit)?=null,
    selected:(IntRange?)->Unit={},onJumped:()->Unit={}) {
    val dark=MaterialTheme.colorScheme.surface.luminance()<0.4f
    val style=MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace,fontSize=font.sp,lineHeight=(font+7).sp,color=MaterialTheme.colorScheme.onSurface)
    CodePane(path, source, change, font, indent, dark, MaterialTheme.colorScheme.primary, style,
        jump, onJumped, selected,
        frame = { content ->
            Surface(Modifier.weight(1f).fillMaxWidth(), shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha=.55f)),
                content = content)
        },
        gutter = { metrics, scroll, lineCount ->
            if(showLines) {
                val density=LocalDensity.current
                val ink=MaterialTheme.colorScheme.onSurfaceVariant
                val paint=remember(ink,font,density){
                    android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color=ink.toArgb();typeface=android.graphics.Typeface.MONOSPACE;textSize=with(density){font.sp.toPx()}
                    }
                }
                val lineNumbers=remember(metrics) {
                    val content=metrics?.layoutInput?.text?.text.orEmpty()
                    var number=0
                    IntArray(metrics?.lineCount ?: 0){i ->
                        val start=metrics!!.getLineStart(i)
                        if(start==0 || content.getOrNull(start-1)=='\n') ++number else 0
                    }
                }
                val digits=lineCount.toString().length
                Canvas(Modifier.width((10+digits*font*0.7f).dp).height(with(density){(metrics?.size?.height ?: 0).toDp()})){
                    if(metrics!=null && lineNumbers.isNotEmpty()){
                        val top=metrics.getLineForVerticalPosition(scroll.value.toFloat()).coerceAtLeast(0)
                        val bottom=metrics.getLineForVerticalPosition((scroll.value+scroll.viewportSize).toFloat()).coerceAtMost(lineNumbers.lastIndex)
                        for(i in top..bottom)if(lineNumbers[i]>0)drawContext.canvas.nativeCanvas.drawText(lineNumbers[i].toString(),0f,metrics.getLineBaseline(i),paint)
                    }
                }
            }
        }
    ) { position, selection, insertIndent ->
        Row(Modifier.fillMaxWidth().padding(end=48.dp),verticalAlignment=Alignment.CenterVertically){
            Text(position,Modifier.weight(1f),maxLines=1,style=MaterialTheme.typography.labelSmall)
            if(!selection.collapsed && ask!=null)ActionIcon("chat","问助手"){ask(selection.min,selection.max)}
            actions()
            ActionIcon("indent","增加缩进"){insertIndent()}
        }
    }
}
