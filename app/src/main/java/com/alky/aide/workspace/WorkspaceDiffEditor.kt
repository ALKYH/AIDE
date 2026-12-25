package com.alky.aide

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.TabRowWithContour

data class WorkspaceDiffRequest(val path:String,val layer:String,val commit:String?=null,val both:Boolean=false,val indexFrom:String?=null,val worktreeFrom:String?=null,val chatThread:String?=null,val chatTurn:String?=null,val event:Long?=null,val baselineEvent:Long?=null):java.io.Serializable

internal fun GitChange.diffRequest(layer:String)=WorkspaceDiffRequest(path,layer,both=index!=null && worktree!=null,
    indexFrom=indexFrom,worktreeFrom=worktreeFrom)

internal data class DiffLine(val text:String,val sign:Char=' ',val old:Int?=null,val new:Int?=null)
private val hunkHeader=Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@.*""")

internal fun diffLines(patch:String):List<DiffLine> = buildList {
    var old=0
    var new=0
    var hunk=false
    for(line in patch.removeSuffix("\n").lineSequence()){
        if(line.startsWith("@@ ")){
            val match=hunkHeader.matchEntire(line)
            hunk=match!=null
            if(match!=null){old=match.groupValues[1].toInt();new=match.groupValues[2].toInt()}
            add(DiffLine(line,'@'))
        }else if(hunk && line.isNotEmpty() && line.first() in " +-"){
            val sign=line.first()
            add(DiffLine(line.drop(1),sign,if(sign!='+')old++ else null,if(sign!='-')new++ else null))
        }else{
            if(line.startsWith("diff --git "))hunk=false
            add(DiffLine(line))
        }
    }
}

@Composable internal fun WorkspaceDiffEditor(ws:Workspace,request:WorkspaceDiffRequest,revision:Int,font:Int,close:()->Unit,edit:(Int)->Unit){
    var layer by rememberSaveable(request){mutableStateOf(request.layer)}
    var lines by remember(request,layer,revision){mutableStateOf<List<DiffLine>?>(null)}
    var error by remember(request,layer,revision){mutableStateOf<String?>(null)}
    val oldPath=if(layer=="工作区")request.worktreeFrom else request.indexFrom
    LaunchedEffect(ws,request,layer,revision){
        try {lines=withContext(Dispatchers.IO){
            val patch=if(ws.isDeviceProject)DeviceJournal(DeviceFiles(ws)).patch(request)
            else if(request.chatThread!=null && request.chatTurn!=null)
                TurnSnapshots(java.io.File(ws.projectDir,"chat-snapshots.git"),ws::file).diff(request.chatThread,request.chatTurn,request.path)
            else ProjectGit(ws).diff(request.path,request.commit,layer,oldPath)
            diffLines(patch)
        }}
        catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage ?: "读取差异失败"}
    }
    val scheme=MaterialTheme.colorScheme
    val dark=scheme.surface.luminance()<.4f
    val green=if(dark)Color(0xff84dca6) else Color(0xff17633b)
    val red=if(dark)Color(0xffffa69e) else Color(0xff952e31)
    val style=MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace,fontSize=font.sp,lineHeight=(font+5).sp)
    val rows=remember(lines){
        val patch=lines.orEmpty()
        val firstHunk=patch.indexOfFirst {it.sign=='@'}
        if(firstHunk>0)patch.subList(firstHunk,patch.size) else patch
    }
    val hunks=remember(rows){rows.indices.filter {rows[it].sign=='@'}}
    val counts=remember(rows){rows.count {it.sign=='+'} to rows.count {it.sign=='-'}}
    val list=key(request,layer){rememberLazyListState()}
    val scope=rememberCoroutineScope()
    val at by remember(list,hunks){derivedStateOf {hunks.indexOfLast {it<=list.firstVisibleItemIndex}}}
    val next=hunks.getOrNull(at+1)
    val previous=hunks.lastOrNull {it<list.firstVisibleItemIndex}
    val fileAvailable=remember(ws,request,layer,revision){request.commit==null && layer=="工作区" &&
        runCatching {ws.file(request.path).isFile}.getOrDefault(false)}
    var wrap by rememberSaveable {mutableStateOf(true)}
    val horizontal=key(request,layer){rememberScrollState()}
    val gutterStyle=MaterialTheme.typography.labelSmall.copy(fontFamily=FontFamily.Monospace)
    Column(Modifier.fillMaxSize()){
        GroupCard {
            val comparison=if(request.baselineEvent!=null)"项目净变更 · 基线 → 最新记录" else if(request.event!=null)"项目增量 · 操作前 → 操作后" else if(request.chatTurn!=null)"本轮修改前 → 修改后" else request.commit?.let {"提交 "+it.take(10)} ?: if(layer=="暂存区")"HEAD → 暂存区" else "暂存区 → 工作区"
            WorkspacePanelHeader(request.path.substringAfterLast('/'),comparison){
                if(fileAvailable)ActionIcon("code","编辑工作区文件"){
                    edit(rows.asSequence().drop(list.firstVisibleItemIndex).firstNotNullOfOrNull {it.new} ?: 1)
                }
                ActionIcon("close","关闭差异",onClick=close)
            }
            if(oldPath!=null || '/' in request.path)Text(oldPath?.let {"$it → "+request.path} ?: request.path,Modifier.padding(start=16.dp,end=16.dp),
                maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall,color=scheme.onSurfaceVariant)
            if(request.both)TabRowWithContour(listOf("工作区","暂存区"),if(layer=="工作区")0 else 1,
                onTabSelected={layer=if(it==0)"工作区" else "暂存区"},modifier=Modifier.fillMaxWidth().padding(horizontal=12.dp),height=40.dp)
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                Text("+${counts.first}",color=green,style=gutterStyle);Spacer(Modifier.width(6.dp))
                Text("−${counts.second}",color=red,style=gutterStyle);Spacer(Modifier.weight(1f))
                if(hunks.isNotEmpty())Text("${(at+1).coerceAtLeast(1)} / ${hunks.size}",style=gutterStyle)
                ActionIcon("up","上一处变更",previous!=null){previous?.let {scope.launch {list.scrollToItem(it)}}}
                ActionIcon("down","下一处变更",next!=null){next?.let {scope.launch {list.scrollToItem(it)}}}
                WorkbenchButton({wrap=!wrap}){Text(if(wrap)"自动换行" else "横向滚动")}
            }
        }
        if(lines==null)Text(error ?: "正在读取差异…",Modifier.padding(12.dp))
        else {
            if(hunks.isNotEmpty())Row(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.width(82.dp)){
                    Text("旧",Modifier.weight(1f),style=gutterStyle,color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                    Text("新",Modifier.weight(1f),style=gutterStyle,color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                    Spacer(Modifier.width(18.dp))
                }
                Text("代码",Modifier.padding(start=5.dp),style=gutterStyle,color=scheme.onSurfaceVariant)
            }
            BoxWithConstraints(Modifier.fillMaxSize()){
                val viewport=maxWidth
                // One horizontal viewport keeps every unwrapped line at the same code column.
                val lineWidth=if(wrap)Modifier.width(viewport) else Modifier.widthIn(min=viewport)
                Box(if(wrap)Modifier.fillMaxSize() else Modifier.fillMaxSize().horizontalScroll(horizontal)){
                    LazyColumn(modifier=lineWidth.fillMaxHeight(),state=list,
                        contentPadding=PaddingValues(top=4.dp,bottom=LocalDockInset.current+60.dp)){
                        items(rows.size,contentType={rows[it].sign}){index->
                            val line=rows[index]
                            val ink=when(line.sign){'+'->green;'-'->red;'@'->scheme.primary;else->scheme.onSurfaceVariant}
                            val bg=if(line.sign in "+-@")lerp(scheme.surface,ink,if(dark).15f else .09f) else scheme.surface
                            val code=line.new!=null || line.old!=null
                            Row(lineWidth.background(bg),verticalAlignment=Alignment.Top){
                                if(code){
                                    Row(Modifier.width(82.dp).then(if(fileAvailable && line.new!=null)
                                        Modifier.clickable(onClickLabel="编辑第 ${line.new} 行"){edit(line.new)} else Modifier)
                                        .padding(vertical=2.dp),verticalAlignment=Alignment.CenterVertically){
                                        Text(line.old?.toString().orEmpty(),Modifier.weight(1f),style=gutterStyle,color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                                        Text(line.new?.toString().orEmpty(),Modifier.weight(1f),style=gutterStyle,color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                                        Text(line.sign.toString(),Modifier.width(18.dp),color=ink,style=gutterStyle,textAlign=TextAlign.Center)
                                    }
                                }
                                val content=remember(line,dark){
                                    val raw=AnnotatedString(line.text.ifEmpty {" "})
                                    if(code)highlight(raw,dark).text else raw
                                }
                                SelectionContainer {Text(content,Modifier.padding(start=5.dp,end=8.dp,top=1.dp,bottom=1.dp),
                                    style=style,color=if(code)scheme.onSurface else ink,softWrap=wrap)}
                            }
                        }
                    }
                }
            }
        }
    }
}
