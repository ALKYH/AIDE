package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal class EditHistory {
    private val undo=ArrayDeque<String>()
    private val redo=ArrayDeque<String>()
    private var head:String?=null
    fun canUndo(text:String)=head==text && undo.isNotEmpty()
    fun canRedo(text:String)=head==text && redo.isNotEmpty()
    fun record(before:String,after:String){
        if(before==after)return
        if(before!=head)undo.clear()
        redo.clear()
        undo.addLast(before)
        var chars=undo.sumOf {it.length.toLong()}
        while(undo.size>64 || (chars>2_000_000 && undo.size>1))chars-=undo.removeFirst().length
        head=after
    }
    fun undo(text:String):String {
        if(!canUndo(text))return text
        redo.addLast(text)
        return undo.removeLast().also {head=it}
    }
    fun redo(text:String):String {
        if(!canRedo(text))return text
        undo.addLast(text)
        return redo.removeLast().also {head=it}
    }
}

@Composable internal fun EditorCommandDialog(action:String,path:String,source:String,close:()->Unit,
    jump:(SourceIssue)->Unit,change:(String)->Unit){
    var query by rememberSaveable {mutableStateOf("")}
    var replacement by rememberSaveable {mutableStateOf("")}
    var selected by rememberSaveable {mutableIntStateOf(0)}
    val lineMode=action=="跳至行"
    val lines=remember(source){source.lines()}
    val target=query.toIntOrNull()
    val hits=remember(source,query){if(lineMode || query.isBlank())emptyList() else findInText(path,source,query,1000)}
    val index=selected.coerceIn(0,(hits.size-1).coerceAtLeast(0))
    val hit=hits.getOrNull(index)
    WorkspaceDialog(onDismissRequest=close,title=action,text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Field(query,{query=it;selected=0},if(lineMode)"行号（1–${lines.size}）" else "查找文本")
        if(!lineMode){
            Field(replacement,{replacement=it},"替换为")
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text(if(hit==null)"0 处匹配" else "${index+1} / ${hits.size} · 第 ${hit.line} 行",Modifier.weight(1f))
                ActionIcon("back","上一处",index>0){selected=index-1}
                ActionIcon("right","下一处",index+1<hits.size){selected=index+1}
            }
            if(hit!=null) Text(hit.message,style=MaterialTheme.typography.bodySmall)
        }
    }},confirmButton={WorkbenchButton({
        val issue=if(lineMode)SourceIssue(path,requireNotNull(target),1,"") else requireNotNull(hit)
        close();jump(issue)
    },enabled=if(lineMode)target!=null && target in 1..lines.size else hit!=null){Text("定位")}},
    dismissButton={Row{
        WorkbenchButton(close){Text("取消")}
        if(!lineMode)WorkbenchButton({
            if(hit!=null){
                change(replaceAt(source,hit.line,hit.column,query,replacement,ignoreCase=true));close();jump(hit)
            }
        },enabled=hit!=null){Text("替换此处")}
    }})
}
