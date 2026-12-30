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
    fun historyChars()=undo.sumOf {it.length.toLong()}+redo.sumOf {it.length.toLong()}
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

internal fun selectedQuery(source:String,range:IntRange?):String {
    if(range==null || range.isEmpty() || range.first<0 || range.last>=source.length || range.last-range.first>=256)return ""
    return source.substring(range).takeIf {it.isNotBlank() && '\n' !in it && '\r' !in it}.orEmpty()
}

// Select the actual occurrence, including when the same word appears twice on a line.
internal fun selectedMatch(source:String,start:Int,hits:List<SourceIssue>):Int {
    if(start !in source.indices || hits.isEmpty())return 0
    var line=1
    var column=1
    for(i in 0 until start){
        if(source[i]=='\n'){line++;column=1} else column++
    }
    return hits.indexOfFirst {it.line==line && it.column==column}
}

@Composable internal fun EditorCommandDialog(action:String,path:String,source:String,close:()->Unit,
    jump:(SourceIssue)->Unit,change:(String)->Unit,initialQuery:String="",selectionStart:Int=-1){
    var query by rememberSaveable {mutableStateOf(initialQuery)}
    var replacement by rememberSaveable {mutableStateOf("")}
    val lineMode=action=="跳至行"
    val lineCount=remember(source,lineMode){if(lineMode)source.lineSequence().count() else 0}
    val target=query.toIntOrNull()
    val hits=remember(source,query){if(lineMode || query.isBlank())emptyList() else findInText(path,source,query,1000)}
    var selected by rememberSaveable {mutableIntStateOf(selectedMatch(source,selectionStart,hits))}
    val index=selected.coerceIn(-1,(hits.size-1).coerceAtLeast(0))
    val hit=hits.getOrNull(index)
    WorkspaceDialog(onDismissRequest=close,title=workLabel(action),text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
        AideInput(query,{query=it;selected=0},label=if(lineMode)uiString(R.string.work_line_1, lineCount) else uiString(R.string.work_find),
            icon=if(lineMode)"code" else "search",clearable=true,
            keyboardType=if(lineMode)androidx.compose.ui.text.input.KeyboardType.Number else androidx.compose.ui.text.input.KeyboardType.Text)
        if(!lineMode){
            AideInput(replacement,{replacement=it},label=uiString(R.string.work_replace_with),icon="diff",clearable=true)
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text(if(index<0)uiString(R.string.work_selection_outside_results) else if(hit==null)uiString(R.string.work_no_matches) else uiString(R.string.work_line, index+1, hits.size, hit.line),Modifier.weight(1f),style=workspaceMeta(),color=MaterialTheme.colorScheme.onSurfaceVariant)
                ActionIcon("back",uiString(R.string.work_previous_match),index>0){selected=index-1}
                ActionIcon("right",uiString(R.string.work_next_match),index+1<hits.size){selected=index+1}
            }
            if(hit!=null)WorkspaceSurface {
                Box(Modifier.padding(12.dp)){MatchPreview(hit.message,query)}
            }
        }
    }},confirmButton={WorkbenchButton({
        val issue=if(lineMode)SourceIssue(path,requireNotNull(target),1,"") else requireNotNull(hit)
        close();jump(issue)
    },enabled=if(lineMode)target!=null && target in 1..lineCount else hit!=null){Text(uiString(R.string.work_go_to))}},
    dismissButton={Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        WorkbenchButton(close){Text(uiString(R.string.work_cancel))}
        if(!lineMode)WorkbenchButton({
            if(hit!=null){
                change(replaceAt(source,hit.line,hit.column,query,replacement,ignoreCase=true));close();jump(hit)
            }
        },enabled=hit!=null){Text(uiString(R.string.work_replace))}
    }})
}
