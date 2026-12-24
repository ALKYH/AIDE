package com.alky.aide

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal suspend fun Workspace.searchSource(query:String,limit:Int=100):List<SourceIssue> = withContext(Dispatchers.IO){
    require(query.isNotBlank() && query.length<=256){"请输入 1 至 256 个字符"}
    val hits=mutableListOf<SourceIssue>()
    for(path in names()){
        ensureActive()
        val text=try{readSource(path)}catch(_:IllegalArgumentException){continue}catch(_:java.io.IOException){continue}
        hits+=findInText(path,text,query,limit-hits.size)
        if(hits.size>=limit)break
    }
    hits
}

internal class ProjectSearchState(initial:String=""){
    var query by mutableStateOf(initial)
    var index=0
    var offset=0
    companion object {
        val Saver=listSaver<ProjectSearchState,Any>(
            save={listOf(it.query,it.index,it.offset)},
            restore={values->ProjectSearchState(values[0] as String).apply {index=values[1] as Int;offset=values[2] as Int}}
        )
    }
}

@Composable internal fun SearchProjectDialog(ws:Workspace,search:ProjectSearchState,close:()->Unit,open:(SourceIssue)->Unit){
    val query=search.query
    val hits by key(query){produceState<List<SourceIssue>?>(null){
        if(query.isNotBlank()){delay(180);value=ws.searchSource(query)}else value=emptyList()
    }}
    WorkspaceDialog(onDismissRequest=close,title="搜索项目内容",text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        Field(query,{search.query=it.take(256);search.index=0;search.offset=0},"搜索文本")
        if(query.isNotBlank())when(val found=hits){
            null->top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth())
            else->{
                Text(if(found.size==100)"显示前 100 处匹配" else "${found.size} 处匹配",style=MaterialTheme.typography.labelMedium)
                val list=rememberLazyListState(search.index,search.offset)
                LazyColumn(Modifier.heightIn(max=360.dp),state=list){items(found){hit->
                    SettingsLink("file",hit.path+":"+hit.line+":"+hit.column,hit.message){
                        search.index=list.firstVisibleItemIndex
                        search.offset=list.firstVisibleItemScrollOffset
                        open(hit)
                    }
                }}
            }
        }
    }},confirmButton={WorkbenchButton(close){Text("关闭")}})
}
