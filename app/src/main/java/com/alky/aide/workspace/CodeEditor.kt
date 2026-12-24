package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

@Composable internal fun ColumnScope.SourceEditor(path:String,source:String,change:(String)->Unit,font:Int,showLines:Boolean,indent:Int,
    jump:SourceIssue?=null,actions:@Composable RowScope.()->Unit={},ask:((Int,Int)->Unit)?=null,
    selected:(IntRange?)->Unit={},viewport:EditorViewport=remember(path){EditorViewport()},
    command:((String)->Unit)?=null,dirty:Boolean=false,selectionBar:@Composable ()->Unit={},
    completion:InlineCodeSource?=null,onJumped:()->Unit={}) {
    val dark=MaterialTheme.colorScheme.surface.luminance()<0.4f
    val style=MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace,fontSize=font.sp,lineHeight=(font+7).sp,color=MaterialTheme.colorScheme.onSurface)
    val touch=LocalTouch.current
    CodePane(path, source, change, font, indent, dark, MaterialTheme.colorScheme.primary, style,
        jump, onJumped, selected, viewport=viewport,completion=completion,
        feedback={touch?.play(if(it)TouchCue.On else TouchCue.Off)},
        suggestionBar={ghost,accept,ignore->InlineActions(path,ghost,accept,ignore)},
        shortcuts = { adjust ->
            Modifier.onPreviewKeyEvent { event->
                if(event.type!=KeyEventType.KeyDown || event.isAltPressed || event.isMetaPressed)return@onPreviewKeyEvent false
                if(event.key==Key.Tab && !event.isCtrlPressed){
                    adjust(event.isShiftPressed)
                    return@onPreviewKeyEvent true
                }
                if(!event.isCtrlPressed || command==null)return@onPreviewKeyEvent false
                val action=when(event.key){
                    Key.F->if(event.isShiftPressed)"搜索项目内容" else "查找与替换"
                    Key.Z->if(event.isShiftPressed)"重做编辑" else "撤销编辑"
                    Key.Y->"重做编辑"
                    Key.S->"保存文件"
                    Key.G->"跳至行"
                    else->return@onPreviewKeyEvent false
                }
                command(action)
                true
            }
        },
        frame = { content ->
            Surface(Modifier.weight(1f).fillMaxWidth(), shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha=.55f)),
                content = content)
        },
        gutter = { metrics, scroll, lineCount, ghost ->
            if(showLines) {
                val density=LocalDensity.current
                val ink=MaterialTheme.colorScheme.onSurfaceVariant
                val paint=remember(ink,font,density){
                    android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color=ink.toArgb();typeface=android.graphics.Typeface.MONOSPACE;textSize=with(density){font.sp.toPx()}
                    }
                }
                val lineNumbers=remember(metrics,ghost){editorLineNumbers(metrics,viewport.selection.start,ghost)}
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
        selectionBar()
        Row(Modifier.fillMaxWidth().padding(end=48.dp),verticalAlignment=Alignment.CenterVertically){
            if(command!=null){
                Column(Modifier.weight(1f).heightIn(min=40.dp).clickable(onClickLabel="跳至行"){command("跳至行")},
                    verticalArrangement=Arrangement.Center){
                    Text((if(dirty)"● " else "")+path.substringAfterLast('/'),maxLines=1,overflow=TextOverflow.Ellipsis,
                        style=MaterialTheme.typography.labelSmall,color=if(dirty)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    Text(position,maxLines=1,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }else Text(position,Modifier.weight(1f),maxLines=1,style=MaterialTheme.typography.labelSmall)
            if(!selection.collapsed && ask!=null)ActionIcon("chat","问助手"){ask(selection.min,selection.max)}
            actions()
            ActionIcon("indent","增加缩进"){insertIndent()}
        }
    }
}
