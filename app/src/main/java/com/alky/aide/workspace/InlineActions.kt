package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal val inlineModes=listOf("关闭","单行","多行")
internal const val inlineHelp="启用后，输入时会将文件名和光标附近的代码发送给当前在线模型。右滑接受，左滑忽略。"

@Composable internal fun InlineActions(path:String,ghost:String,accept:(Boolean)->Unit,dismiss:()->Unit){
    val multiple=firstLineLength(ghost)<ghost.length
    val color=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(end=50.dp).heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){
            Text(path.substringAfterLast('/'),style=MaterialTheme.typography.labelSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(if(multiple)"多行补全" else "行内补全",color=color.primary,style=MaterialTheme.typography.labelSmall,maxLines=1)
        }
        Surface(Modifier.completionSwipe({accept(false)},dismiss).semantics {
            contentDescription="补全操作，右滑接受，左滑忽略"
        },shape=RoundedCornerShape(24.dp),color=color.surfaceContainerHigh){
            Row(verticalAlignment=Alignment.CenterVertically){
                WorkbenchButton(dismiss){
                    Glyph("back",15,tint=color.onSurfaceVariant)
                    Text("忽略",color=color.onSurfaceVariant)
                }
                if(multiple)WorkbenchButton({accept(true)}){Text("一行")}
                WorkbenchButton({accept(false)}){
                    Text("接受")
                    Glyph("right",15)
                }
            }
        }
    }
}

@Composable internal fun InlineModeDialog(mode:String,model:String?,select:(String)->Unit,
    configure:()->Unit,close:()->Unit){
    WorkspaceDialog(onDismissRequest=close,title="行内补全",text={
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text(inlineHelp,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            top.yukonga.miuix.kmp.basic.TabRowWithContour(inlineModes,inlineModes.indexOf(mode).coerceAtLeast(0),
                onTabSelected={select(inlineModes[it])},modifier=Modifier.fillMaxWidth(),height=42.dp)
            if(model==null)WorkbenchButton(configure){Glyph("model",18);Text("选择在线模型")}
            else Text(model,style=MaterialTheme.typography.labelSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    },confirmButton={WorkbenchButton(close){Text("完成")}})
}
