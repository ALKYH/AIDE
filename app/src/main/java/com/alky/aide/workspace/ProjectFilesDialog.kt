package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ProjectFilesDialog(ws: Workspace, mode: String, initialDirectory:String="", onClose: () -> Unit, select: (String, Boolean) -> Unit) {
    val creating = mode == "create"
    val names = remember(ws,creating) { if(creating) emptyList() else ws.names() }
    var value by rememberSaveable { mutableStateOf(if(creating && initialDirectory.isNotBlank()) "$initialDirectory/" else "") }
    var error by remember { mutableStateOf("") }
    fun choose(path: String) {
        runCatching {
            require(path.split('/').none { it.isBlank() || it == "." || it == ".." }) { uiString(R.string.work_enter_a_valid_relative_path) }
            ws.file(path)
            select(path, creating)
        }.onFailure { error = it.localizedMessage?.let(::workError) ?: uiString(R.string.work_file_operation_failed) }
    }
    WorkspaceDialog(onDismissRequest=onClose,title=if(creating) uiString(R.string.work_new_project_file) else uiString(R.string.work_open_project_file),
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            AideInput(value,{value=it;error=""},label=if(creating)uiString(R.string.work_file_name_or_relative_path) else uiString(R.string.work_search_paths),icon=if(creating)"file" else "search",clearable=!creating)
            if(creating && !ws.isRepository && !ws.file(kotlinEntry).isFile) WorkbenchButton({value=kotlinEntry},emphasis=WorkbenchEmphasis.Secondary){Text(uiString(R.string.work_kotlin_entry_point))}
            if(!creating){
                val matches=remember(names,value){names.filter {it.contains(value,true)}}
                LazyColumn(Modifier.heightIn(max=320.dp)){
                    if(matches.isEmpty())item {WorkspaceEmpty("search",if(value.isBlank())uiString(R.string.work_no_project_files) else uiString(R.string.work_no_matching_files))}
                    items(matches,key={it}) { path ->
                        top.yukonga.miuix.kmp.basic.BasicComponent(onClick={choose(path)},
                            insideMargin=PaddingValues(horizontal=6.dp,vertical=8.dp)){
                            MovingFileLabel(path,false,false,showPath=true)
                        }
                    }
                }
            }
            if(error.isNotEmpty())Text(error,style=workspaceMeta(),color=MaterialTheme.colorScheme.error)
        }},
        confirmButton={if(creating) WorkbenchButton({choose(value.trim())},enabled=value.isNotBlank(),emphasis=WorkbenchEmphasis.Primary){Text(uiString(R.string.work_create))}},
        dismissButton={WorkbenchButton(onClose){Text(uiString(R.string.work_close))}})
}
