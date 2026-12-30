package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.BasicComponent

internal fun findInText(path:String,source:String,query:String,limit:Int):List<SourceIssue> {
    if(query.isEmpty())return emptyList()
    val hits=mutableListOf<SourceIssue>()
    for((lineIndex,line) in source.lineSequence().withIndex()) {
        var start=0
        while(hits.size<limit){
            val at=line.indexOf(query,start,ignoreCase=true)
            if(at<0)break
            val preview=line.substring((at-35).coerceAtLeast(0),(at+query.length+70).coerceAtMost(line.length)).trim()
            hits+=SourceIssue(path,lineIndex+1,at+1,preview)
            start=at+query.length
        }
        if(hits.size==limit)break
    }
    return hits
}

internal fun replaceAt(source:String,line:Int,column:Int,before:String,after:String,ignoreCase:Boolean=false):String {
    require(line>0 && column>0 && before.isNotEmpty()){"请输入有效行列和要替换的文本"}
    var start=0
    repeat(line-1){
        val newline=source.indexOf('\n',start)
        require(newline>=0){"行号已失效，请重新查找"}
        start=newline+1
    }
    val end=source.indexOf('\n',start).let {if(it<0)source.length else it}
    require(column-1<=end-start){"列号已失效，请重新查找"}
    val at=start+column-1
    require(source.regionMatches(at,before,0,before.length,ignoreCase)){
        // Report a unique same-line match, but do not silently retarget an edit.
        val row=source.substring(start,end)
        val match=row.indexOf(before,ignoreCase=ignoreCase)
        if(match>=0 && row.lastIndexOf(before,ignoreCase=ignoreCase)==match)
            "位置不匹配，未修改。原文在第 $line 行第 ${match+1} 列唯一匹配，请核对后使用该位置。"
        else "源码已变化，请重新查找"
    }
    return source.replaceRange(at,at+before.length,after)
}

internal suspend fun Workspace.searchSource(query:String,limit:Int=100,policy:ToolReviewPolicy?=null):List<SourceIssue> = withContext(Dispatchers.IO){
    require(query.isNotBlank() && query.length<=256){"请输入 1 至 256 个字符"}
    val hits=mutableListOf<SourceIssue>()
    for(path in names()){
        ensureActive()
        if(policy!=null && !policy.allowsBulkRead(path))continue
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
    WorkspaceDialog(onDismissRequest=close,title=uiString(R.string.work_search_project),text={Column(verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
        AideInput(query,{search.query=it.take(256);search.index=0;search.offset=0},
            label=uiString(R.string.work_search_text),icon="search",clearable=true)
        if(query.isNotBlank())when(val found=hits){
            null->top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth())
            else->{
                Text(if(found.size==100)uiString(R.string.work_first_100_matches) else uiString(R.string.work_matches, found.size),style=workspaceMeta(),color=MaterialTheme.colorScheme.onSurfaceVariant)
                val list=rememberLazyListState(search.index,search.offset)
                LazyColumn(Modifier.heightIn(max=360.dp),state=list){items(found){hit->
                    SearchHit(hit,query){
                        search.index=list.firstVisibleItemIndex
                        search.offset=list.firstVisibleItemScrollOffset
                        open(hit)
                    }
                }}
            }
        }
    }},confirmButton={WorkbenchButton(close){Text(uiString(R.string.work_close))}})
}

@Composable internal fun MatchPreview(message:String,query:String){
    val colors=MaterialTheme.colorScheme
    val accent=colors.primary
    val preview=remember(message,query,accent){
        buildAnnotatedString {
            append(message)
            if(query.isNotEmpty()){
                val highlight=SpanStyle(color=accent,background=accent.copy(alpha=.12f),fontWeight=FontWeight.SemiBold)
                var offset=message.indexOf(query,ignoreCase=true)
                while(offset>=0){
                    addStyle(highlight,offset,offset+query.length)
                    offset=message.indexOf(query,offset+query.length,ignoreCase=true)
                }
            }
        }
    }
    Text(preview,style=workspaceMeta(),color=colors.onSurfaceVariant,fontFamily=FontFamily.Monospace,
        maxLines=3,overflow=TextOverflow.Ellipsis)
}

@Composable private fun SearchHit(hit:SourceIssue,query:String,open:()->Unit){
    val colors=MaterialTheme.colorScheme
    BasicComponent(modifier=Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)),
        insideMargin=PaddingValues(horizontal=8.dp,vertical=10.dp),onClick=open){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            WorkspaceFileIcon(hit.path,false,compact=true)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(hit.path+":"+hit.line+":"+hit.column,style=workspaceBody(),color=colors.onSurface,
                    maxLines=1,overflow=TextOverflow.MiddleEllipsis)
                MatchPreview(hit.message,query)
            }
        }
    }
}
