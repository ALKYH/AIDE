package com.alky.aide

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

data class WorkspaceDiffRequest(val path:String,val layer:String,val commit:String?=null,val both:Boolean=false,val indexFrom:String?=null,val worktreeFrom:String?=null):java.io.Serializable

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

@Composable internal fun WorkspaceDiffEditor(ws:Workspace,request:WorkspaceDiffRequest,revision:Int,font:Int,close:()->Unit){
    var layer by rememberSaveable(request){mutableStateOf(request.layer)}
    var lines by remember(request,layer,revision){mutableStateOf<List<DiffLine>?>(null)}
    var error by remember(request,layer,revision){mutableStateOf<String?>(null)}
    val oldPath=if(layer=="工作区")request.worktreeFrom else request.indexFrom
    LaunchedEffect(ws,request,layer,revision){
        try {lines=withContext(Dispatchers.IO){diffLines(ProjectGit(ws).diff(request.path,request.commit,layer,oldPath))}}
        catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage ?: "读取差异失败"}
    }
    val scheme=MaterialTheme.colorScheme
    val dark=scheme.surface.luminance()<.4f
    val green=if(dark)Color(0xff84dca6) else Color(0xff17633b)
    val red=if(dark)Color(0xffffa69e) else Color(0xff952e31)
    val style=MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace,fontSize=font.sp,lineHeight=(font+5).sp)
    Column(Modifier.fillMaxSize()){
        GroupCard {
            val comparison=request.commit?.let {"提交 "+it.take(10)} ?: if(layer=="暂存区")"HEAD → 暂存区" else "暂存区 → 工作区"
            WorkspacePanelHeader("文件差异",comparison){ActionIcon("back","关闭差异",onClick=close)}
            Text(oldPath?.let {"$it → "+request.path} ?: request.path,Modifier.padding(start=16.dp,end=16.dp,bottom=10.dp),style=MaterialTheme.typography.bodySmall)
            if(request.both)TabRowWithContour(listOf("工作区","暂存区"),if(layer=="工作区")0 else 1,
                onTabSelected={layer=if(it==0)"工作区" else "暂存区"},modifier=Modifier.fillMaxWidth().padding(horizontal=12.dp),height=40.dp)
        }
        val rows=lines
        if(rows==null)Text(error ?: "正在读取差异…",Modifier.padding(12.dp))
        else key(request,layer){
            LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(top=6.dp,bottom=LocalDockInset.current+64.dp)){
                items(rows){line->
                    val ink=when(line.sign){'+'->green;'-'->red;'@'->scheme.primary;else->scheme.onSurface}
                    val bg=if(line.sign in "+-@")lerp(scheme.surface,ink,if(dark).15f else .10f) else scheme.surface
                    Row(Modifier.fillMaxWidth().background(bg).padding(start=4.dp,end=8.dp,top=1.dp,bottom=1.dp)){
                        if(line.old!=null || line.new!=null){
                            val gutter=MaterialTheme.typography.labelSmall.copy(fontFamily=FontFamily.Monospace)
                            Text(line.old?.toString().orEmpty(),Modifier.widthIn(min=30.dp),style=gutter,color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                            Text(line.new?.toString().orEmpty(),Modifier.widthIn(min=30.dp),style=gutter,color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                            Text(line.sign.toString(),Modifier.width(20.dp),color=ink,style=style,textAlign=TextAlign.Center)
                        }
                        SelectionContainer {Text(line.text.ifEmpty {" "},style=style,color=ink)}
                    }
                }
            }
        }
    }
}
