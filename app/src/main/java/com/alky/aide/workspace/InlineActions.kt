package com.alky.aide

import androidx.compose.foundation.layout.*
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

@Composable internal fun InlineActions(ghost:String,accept:(Boolean)->Unit,dismiss:()->Unit){
    val multiple=firstLineLength(ghost)<ghost.length
    val color=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top=WorkbenchGap,end=56.dp).heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
        Text(if(multiple)uiString(R.string.work_multiline_completion) else uiString(R.string.work_inline_completion),Modifier.weight(1f),color=color.primary,
            style=workspaceMeta(),maxLines=1,overflow=TextOverflow.Ellipsis)
        Surface(Modifier.completionSwipe({accept(false)},dismiss).semantics {
            contentDescription=uiString(R.string.work_swipe_right_to_accept_or_left)
        },shape=workspaceShape(),color=color.surfaceContainer){
            Row(verticalAlignment=Alignment.CenterVertically){
                WorkbenchButton(dismiss){
                    Glyph("back",15,tint=color.onSurfaceVariant)
                    Text(uiString(R.string.work_dismiss),color=color.onSurfaceVariant)
                }
                if(multiple)WorkbenchButton({accept(true)}){Text(uiString(R.string.work_one_line))}
                WorkbenchButton({accept(false)}){
                    Text(uiString(R.string.work_accept))
                    Glyph("right",15)
                }
            }
        }
    }
}

@Composable internal fun InlineModeDialog(mode:String,model:String?,select:(String)->Unit,
    configure:()->Unit,close:()->Unit){
    WorkspaceDialog(onDismissRequest=close,title=uiString(R.string.work_inline_completion),text={
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text(uiString(R.string.work_typing_sends_the_file_name_and),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            top.yukonga.miuix.kmp.basic.TabRowWithContour(inlineModes.map(::workLabel),inlineModes.indexOf(mode).coerceAtLeast(0),
                onTabSelected={select(inlineModes[it])},modifier=Modifier.fillMaxWidth(),height=42.dp)
            if(model==null)WorkbenchButton(configure){Glyph("model",18);Text(uiString(R.string.work_select_an_online_model))}
            else Text(displayModelName(model),style=MaterialTheme.typography.labelSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    },confirmButton={WorkbenchButton(close){Text(uiString(R.string.work_done))}})
}
