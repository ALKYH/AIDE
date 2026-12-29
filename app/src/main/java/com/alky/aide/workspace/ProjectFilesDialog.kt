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
            require(path.split('/').none { it.isBlank() || it == "." || it == ".." }) { "请输入有效的相对路径" }
            ws.file(path)
            select(path, creating)
        }.onFailure { error = it.localizedMessage ?: "文件操作失败" }
    }
    WorkspaceDialog(onDismissRequest=onClose,title=if(creating) "新建项目文件" else "打开项目文件",
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            AideInput(value,{value=it;error=""},label=if(creating)"文件名或相对路径" else "搜索路径",icon=if(creating)"file" else "search",clearable=!creating)
            if(creating && !ws.isRepository && !ws.file(kotlinEntry).isFile) WorkbenchButton({value=kotlinEntry},emphasis=WorkbenchEmphasis.Secondary){Text("Kotlin 启动入口")}
            if(!creating){
                val matches=remember(names,value){names.filter {it.contains(value,true)}}
                LazyColumn(Modifier.heightIn(max=320.dp)){
                    if(matches.isEmpty())item {WorkspaceEmpty("search",if(value.isBlank())"暂无项目文件" else "没有匹配的文件")}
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
        confirmButton={if(creating) WorkbenchButton({choose(value.trim())},enabled=value.isNotBlank(),emphasis=WorkbenchEmphasis.Primary){Text("创建")}},
        dismissButton={WorkbenchButton(onClose){Text("关闭")}})
}
