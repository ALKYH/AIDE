package com.alky.aide

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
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

// Index the patch on its decoding worker. Keep at most two lazily opened
// layers for this file/revision and release them when the diff pane closes.
private class DiffFrame(val layer:String,patch:String,val editable:Boolean){
    val rows:List<DiffLine>
    val hunks=mutableListOf<Int>()
    var added=0
    var removed=0
    var digits=1
    var hasOld=false
    var hasNew=false
    init {
        val parsed=diffLines(patch)
        val first=parsed.indexOfFirst {it.sign=='@'}.coerceAtLeast(0)
        rows=if(first==0)parsed else parsed.subList(first,parsed.size)
        var largest=0
        rows.forEachIndexed {index,line->
            when(line.sign){
                '@'->hunks.add(index)
                '+'->added++
                '-'->removed++
            }
            hasOld=hasOld || line.old!=null
            hasNew=hasNew || line.new!=null
            largest=maxOf(largest,line.old ?: 0,line.new ?: 0)
        }
        digits=largest.toString().length
    }
}

@Composable internal fun WorkspaceDiffEditor(ws:Workspace,request:WorkspaceDiffRequest,revision:Int,font:Int,close:()->Unit,edit:(Int)->Unit){
    var layer by rememberSaveable(request){mutableStateOf(request.layer)}
    val frames=remember(ws,request,revision){mutableStateMapOf<String,DiffFrame>()}
    var last by remember(ws,request,revision){mutableStateOf<DiffFrame?>(null)}
    var error by remember(ws,request,layer,revision){mutableStateOf<String?>(null)}
    LaunchedEffect(ws,request,layer,revision){
        val target=layer
        val oldPath=if(target=="工作区")request.worktreeFrom else request.indexFrom
        try {
            val loaded=frames[target] ?: withContext(Dispatchers.IO){
                val patch=if(ws.isDeviceProject)DeviceJournal(DeviceFiles(ws)).patch(request)
                else if(request.chatThread!=null && request.chatTurn!=null)
                    TurnSnapshots(java.io.File(ws.projectDir,"chat-snapshots.git"),ws::file).diff(request.chatThread,request.chatTurn,request.path)
                else ProjectGit(ws).diff(request.path,request.commit,target,oldPath)
                val editable=request.commit==null && target=="工作区" &&
                    runCatching {ws.file(request.path).isFile}.getOrDefault(false)
                DiffFrame(target,patch,editable)
            }
            frames[target]=loaded
            last=loaded
        }
        catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_load_diff)}
    }
    val loading=frames[layer]==null && error==null
    // Retain the previous viewport during a slow switch, but block interaction
    // until the selected layer has arrived to avoid editing the wrong line.
    val frame=frames[layer] ?: last.takeIf {loading}
    val shown=frame?.layer ?: layer
    val oldPath=if(shown=="工作区")request.worktreeFrom else request.indexFrom
    val scheme=MaterialTheme.colorScheme
    val dark=scheme.surface.luminance()<.4f
    val green=if(dark)Color(0xff84dca6) else Color(0xff17633b)
    val red=if(dark)Color(0xffffa69e) else Color(0xff952e31)
    val markdown=request.path.endsWith(".md",true) || request.path.endsWith(".markdown",true) || request.path.endsWith(".mdx",true)
    val style=chatBody().copy(fontFamily=if(markdown)FontFamily.Default else FontFamily.Monospace,fontSize=font.sp,lineHeight=(font+6).sp)
    val rows=frame?.rows.orEmpty()
    val hunks=frame?.hunks.orEmpty()
    val workingList=rememberLazyListState()
    val stagedList=rememberLazyListState()
    val list=if(shown=="暂存区")stagedList else workingList
    val scope=rememberCoroutineScope()
    val touch=LocalTouch.current
    val pulse=remember(frame){Animatable(0f)}
    var destination by remember(frame){mutableIntStateOf(-1)}
    var moving by remember {mutableStateOf<Job?>(null)}
    DisposableEffect(frame){onDispose {moving?.cancel()}}
    LaunchedEffect(frame,list){
        list.interactionSource.interactions.collect {if(it is DragInteraction.Start)destination=-1}
    }
    fun navigate(index:Int){
        moving?.cancel()
        touch?.play(TouchCue.Detent)
        moving=scope.launch {
            pulse.snapTo(0f)
            val gap=kotlin.math.abs(index-list.firstVisibleItemIndex)
            if(gap<=list.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1))list.animateScrollToItem(index)
            else list.scrollToItem(index)
            destination=index
            pulse.snapTo(1f)
            pulse.animateTo(0f,tween(560))
        }
    }
    // A last hunk often cannot reach the top of a short diff. Keep the
    // explicitly selected hunk current until the user scrolls again.
    val navigation by remember(list,frame){derivedStateOf {
        val target=destination.takeIf {it>=0 && list.layoutInfo.visibleItemsInfo.any {row->row.index==it}}
        val found=hunks.binarySearch(target ?: list.firstVisibleItemIndex)
        val ordinal=if(found>=0)found else -found-2
        ordinal to (if(found>=0)ordinal-1 else ordinal)
    }}
    val at=navigation.first
    val next=hunks.getOrNull(at+1)
    val previous=hunks.getOrNull(navigation.second)
    val fileAvailable=frame?.editable==true && !loading
    var wrap by rememberSaveable {mutableStateOf(true)}
    val workScroll=rememberScrollState()
    val indexScroll=rememberScrollState()
    val horizontal=if(shown=="暂存区")indexScroll else workScroll
    val gutterStyle=workspaceMeta().copy(fontFamily=FontFamily.Monospace,fontSize=11.sp,lineHeight=style.lineHeight)
    val digits=frame?.digits ?: 1
    val density=LocalDensity.current
    val signWidth=with(density){maxOf(18.dp,15.sp.toDp())}
    // A wholly added or removed file needs just one number column.
    val hasOld=frame?.hasOld==true
    val hasNew=frame?.hasNew==true
    val gutterWidth=with(density){maxOf(26.dp,(7*digits+10).sp.toDp())*(if(hasOld && hasNew)2 else 1)+signWidth}
    val empty=rows.isEmpty() || rows.size==1 && (rows.first().text=="无文本差异" || rows.first().text.isBlank())
    val paper=workspacePaper()
    Column(Modifier.fillMaxSize()){
        WorkspaceSurface {
            val comparison=if(request.baselineEvent!=null)uiString(R.string.work_net_changes_baseline_latest) else if(request.event!=null)uiString(R.string.work_change_before_after) else if(request.chatTurn!=null)uiString(R.string.work_turn_before_after) else request.commit?.let {uiString(R.string.work_commit)+it.take(10)} ?: if(shown=="暂存区")uiString(R.string.work_head_index) else uiString(R.string.work_index_working_tree)
            WorkspacePanelHeader(request.path.substringAfterLast('/'),comparison){
                if(shown=="工作区" && request.commit==null && (fileAvailable || loading))ActionIcon("code",uiString(R.string.work_edit_file),fileAvailable){
                    edit(rows.listIterator(list.firstVisibleItemIndex.coerceAtMost(rows.size)).asSequence().firstNotNullOfOrNull {it.new} ?: 1)
                }
                ActionIcon("close",uiString(R.string.work_close_diff),onClick=close)
            }
            if(oldPath!=null || '/' in request.path)Text(oldPath?.let {"$it → "+request.path} ?: request.path,
                Modifier.padding(start=14.dp,end=14.dp,bottom=4.dp),maxLines=2,overflow=TextOverflow.Ellipsis,
                style=workspaceMeta(),color=scheme.onSurfaceVariant)
            if(request.both)TabRowWithContour(listOf("工作区","暂存区").map(::workLabel),if(layer=="工作区")0 else 1,
                onTabSelected={layer=if(it==0)"工作区" else "暂存区";touch?.play(TouchCue.Detent)},
                modifier=Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=5.dp),height=42.dp)
            if(frame==null && loading)Box(Modifier.fillMaxWidth().height(48.dp).padding(horizontal=12.dp),contentAlignment=Alignment.Center){
                GitLoading(true)
            }
            if(frame!=null && !empty)BoxWithConstraints(Modifier.fillMaxWidth().padding(start=12.dp,end=4.dp)){
                val short=maxWidth < (335*density.fontScale).dp
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        ChatSwap(frame.added){WorkspaceBadge("+$it",tint=green)}
                        ChatSwap(frame.removed){WorkspaceBadge("−$it",tint=red)}
                    }
                    if(hunks.size>1){
                        Text("${(at+1).coerceAtLeast(1)} / ${hunks.size}",
                            Modifier.padding(horizontal=4.dp),style=workspaceMeta(),color=scheme.onSurfaceVariant,maxLines=1)
                        ActionIcon("up",uiString(R.string.work_previous_change),!loading && previous!=null){previous?.let(::navigate)}
                        ActionIcon("down",uiString(R.string.work_next_change),!loading && next!=null){next?.let(::navigate)}
                    }
                    val mode=if(wrap)uiString(R.string.work_wrap_lines) else uiString(R.string.work_scroll_horizontally)
                    if(short)ActionIcon(if(wrap)"fillDraft" else "expand",mode){wrap=!wrap}
                    else WorkbenchButton({wrap=!wrap}){ChatSwap(mode){Text(it,style=workspaceMeta())}}
                }
            }
        }
        if(frame==null){
            if(error!=null)WorkspaceEmpty("warning",uiString(R.string.work_could_not_load_diff),error.orEmpty(),Modifier.gitArrival(error.orEmpty()))
        }else if(empty)WorkspaceEmpty("diff",uiString(R.string.work_no_text_changes),modifier=Modifier.gitArrival(frame))
        else {
            val direction=if(!request.both)0 else if(shown=="暂存区")1 else -1
            val viewportMotion=Modifier.fillMaxSize().gitArrival(frame,direction=direction)
                .then(if(loading)Modifier.blockExitingPanel() else Modifier)
            Box(Modifier.weight(1f)){
                Column(viewportMotion){
                    if(hunks.isNotEmpty())Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                        Row(Modifier.width(gutterWidth)){
                            if(hasOld)Text(uiString(R.string.work_old),Modifier.weight(1f),style=workspaceMeta(),color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                            if(hasNew)Text(uiString(R.string.work_new),Modifier.weight(1f),style=workspaceMeta(),color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                            Spacer(Modifier.width(signWidth))
                        }
                        Text(uiString(R.string.work_code),Modifier.padding(start=7.dp),style=workspaceMeta(),color=scheme.onSurfaceVariant)
                    }else Spacer(Modifier.height(WorkbenchGap))
                    BoxWithConstraints(Modifier.fillMaxSize().clip(workspaceShape()).background(paper)){
                        val viewport=maxWidth
                        // One horizontal viewport keeps every unwrapped line at the same code column.
                        val lineWidth=if(wrap)Modifier.width(viewport) else Modifier.widthIn(min=viewport)
                        Box(if(wrap)Modifier.fillMaxSize() else Modifier.fillMaxSize().horizontalScroll(horizontal)){
                            LazyColumn(modifier=lineWidth.fillMaxHeight(),state=list,
                                contentPadding=PaddingValues(bottom=LocalDockInset.current+60.dp)){
                                items(rows.size,contentType={rows[it].sign}){index->
                                    val line=rows[index]
                                    val ink=when(line.sign){'+'->green;'-'->red;'@'->scheme.primary;else->scheme.onSurfaceVariant}
                                    val bg=if(line.sign in "+-@")lerp(paper,ink,if(dark).15f else .09f) else paper
                                    val code=line.new!=null || line.old!=null
                                    Row(lineWidth.drawBehind {
                                        drawRect(bg)
                                        if(line.sign=='@' && destination==index && pulse.value>0f)
                                            drawRect(ink.copy(alpha=.18f*pulse.value))
                                        if(code)drawRect(ink.copy(alpha=.05f),size=Size(gutterWidth.toPx(),size.height))
                                    },verticalAlignment=Alignment.Top){
                                        if(code){
                                            Row(Modifier.width(gutterWidth).then(if(fileAvailable && line.new!=null)
                                                Modifier.clickable(onClickLabel=uiString(R.string.work_edit_line, line.new.toString())){edit(line.new)} else Modifier)
                                                .padding(vertical=2.dp),verticalAlignment=Alignment.CenterVertically){
                                                if(hasOld)Text(line.old?.toString().orEmpty(),Modifier.weight(1f),style=gutterStyle,color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                                                if(hasNew)Text(line.new?.toString().orEmpty(),Modifier.weight(1f),style=gutterStyle,color=scheme.onSurfaceVariant,textAlign=TextAlign.End)
                                                Text(line.sign.toString(),Modifier.width(signWidth),color=ink,style=gutterStyle,textAlign=TextAlign.Center)
                                            }
                                        }
                                        val content=remember(line,dark,markdown){
                                            val message=if(!code && line.text=="\\ No newline at end of file")uiString(R.string.work_no_newline_at_end_of_file) else line.text
                                            val raw=AnnotatedString(message.ifEmpty {" "})
                                            if(code && !markdown)highlight(raw,dark).text else raw
                                        }
                                        SelectionContainer {Text(content,Modifier.padding(start=if(code)7.dp else 12.dp,end=8.dp,
                                            top=if(code)2.dp else 7.dp,bottom=if(code)2.dp else 7.dp),
                                            style=if(line.sign=='@')gutterStyle else if(code)style else workspaceMeta(),color=if(code)scheme.onSurface else ink,softWrap=wrap)}
                                    }
                                }
                            }
                        }
                    }
                }
                if(loading)GitLoading(true)
            }
        }
    }
}
