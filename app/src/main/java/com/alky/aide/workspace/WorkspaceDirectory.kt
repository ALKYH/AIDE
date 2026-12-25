package com.alky.aide

import androidx.compose.animation.core.animate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class DirectoryIndex(val sourceFiles:Set<String>,val folders:Set<String>,val paths:List<String>){
    private val children=paths.groupBy {it.substringBeforeLast('/',"")}

    val lastChildren=children.values.mapTo(hashSetOf()){it.last()}
    fun childrenOf(path:String)=children[path].orEmpty()

    fun visible(expanded:Set<String>):List<String> = buildList {
        val pending=ArrayDeque(children[""].orEmpty().asReversed())
        while(pending.isNotEmpty()){
            val path=pending.removeLast()
            add(path)
            if(path in expanded)pending.addAll(children[path].orEmpty().asReversed())
        }
    }
}

private fun parents(path:String):List<String>{
    val result=mutableListOf<String>()
    var slash=path.indexOf('/')
    while(slash>=0){
        result.add(path.substring(0,slash))
        slash=path.indexOf('/',slash+1)
    }
    return result
}

private fun readDirectory(ws:Workspace,previous:DirectoryIndex?):DirectoryIndex{
    val names=mutableSetOf<String>()
    val folders=mutableSetOf<String>()
    for(entry in ws.entries()){
        val path=entry.relativeTo(ws.root).invariantSeparatorsPath
        if(entry.isDirectory)folders.add(path) else if(entry.isFile)names.add(path)
    }
    if(previous!=null && names==previous.sourceFiles && folders==previous.folders)return previous
    // Build the folder-first ordering key once per entry, outside composition.
    val paths=(folders+names).map {path->
        var prefix=""
        val key=path.split('/').joinToString("/") {part->
            prefix=if(prefix.isEmpty())part else "$prefix/$part"
            (if(prefix in folders)"0" else "1")+part
        }
        key to path
    }.sortedBy {it.first}.map {it.second}
    return DirectoryIndex(names,folders,paths)
}

@Composable
internal fun WorkspaceDirectoryButton(mode:String,expand:()->Unit,show:()->Unit) {
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    fun open(){focus.clearFocus();keyboard?.hide();show()}
    val threshold=with(LocalDensity.current){28.dp.toPx()}
    var pull by remember {mutableFloatStateOf(0f)}
    val files=mode!="Git"
    Box(Modifier.draggable(
        state=rememberDraggableState {delta->pull=(pull+delta).coerceAtLeast(0f)},
        orientation=Orientation.Vertical,onDragStarted={pull=0f},onDragStopped={if(pull>=threshold*4){focus.clearFocus();keyboard?.hide();expand()} else if(pull>=threshold)open()}
    )){
        ActionIcon(if(files)"files" else "graph","工作区目录",onClick=::open)
    }
}

@Composable internal fun WorkspaceDirectorySheet(ws:Workspace,directory:String,current:String,mode:String,revision:Int,
    visible:MutableState<Boolean>,reveal:MutableFloatState,selectMode:(String)->Unit,browse:(String)->Unit,expand:()->Unit,showDiff:(GitChange)->Unit,open:(String)->Unit,create:()->Unit,
    deviceContent:(@Composable (Boolean)->Unit)?=null) {
    val listMotion=LocalWorkspaceListMotion.current
    val files=mode!="Git"
    val backdrop=remember {mutableFloatStateOf(0f)}
    val threshold=with(LocalDensity.current){28.dp.toPx()}
    var refresh by remember {mutableIntStateOf(0)}
    val keyboard=LocalSoftwareKeyboardController.current
    var index by remember(ws,revision){mutableStateOf<DirectoryIndex?>(null)}
    RetainedWorkspacePanel(visible.value,Modifier.padding(top=WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()+ProjectBarHeight).graphicsLayer {clip=true}){
        val showing=visible.value
        val focusManager=LocalFocusManager.current
        var ownsFocus by remember {mutableStateOf(false)}
        LaunchedEffect(showing,ws,revision,files){
            if(deviceContent!=null || !showing || !files)return@LaunchedEffect
            val previous=index
            index=withContext(Dispatchers.IO){readDirectory(ws,previous)}
        }
        var tree by remember(ws,revision,showing,refresh){mutableStateOf<GitWorkingTree?>(null)}
        var gitError by remember(ws,revision,showing,refresh){mutableStateOf<String?>(null)}
        LaunchedEffect(showing,files,ws,revision,refresh){
            if(deviceContent==null && showing && tree==null && (!files || ws.isRepository || java.io.File(ws.projectDir,"history.git").exists()))try {tree=withContext(Dispatchers.IO){ProjectGit(ws).workingTree()}}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){gitError=e.localizedMessage ?: "读取变更失败"}
        }
        val changeMap=remember(tree){tree?.changes.orEmpty().associateBy {it.path}}
        val previewPage by rememberUpdatedState(mode)
        val currentIndex by rememberUpdatedState(index)
        val currentTree by rememberUpdatedState(tree)
        val folders=index?.folders.orEmpty()
        var visibleDirs by remember(ws,current){mutableStateOf(parents(current).toSet())}
        var query by rememberSaveable {mutableStateOf("")}
        var searching by rememberSaveable {mutableStateOf(false)}
        val searchFocus=remember {FocusRequester()}
        val entries=if(query.isBlank())remember(index,visibleDirs){index?.visible(visibleDirs).orEmpty()} else {
            val matches by produceState(emptyList<String>(),index,query){
                val snapshot=index
                value=withContext(Dispatchers.Default){snapshot?.paths.orEmpty().filter {it !in folders && it.contains(query,true)}}
            }
            matches
        }
        val scope=rememberCoroutineScope()
        var motion by remember {mutableStateOf<Job?>(null)}
        var extra by remember {mutableFloatStateOf(0f)}
        var handingOff by remember {mutableStateOf(false)}
        fun settle(open:Boolean){
            motion?.cancel()
            handingOff=false
            motion=scope.launch {
                if(extra!=0f || listMotion?.active==true)launch {
                    val initial=extra
                    val initialProgress=reveal.floatValue
                    animate(1f,0f,animationSpec=panelSpring()){v,_->
                        extra=initial*v.coerceIn(0f,1f)
                        if(listMotion?.active==true)reveal.floatValue=initialProgress*v.coerceIn(0f,1f)
                    }
                    listMotion?.finish();reveal.floatValue=1f
                }
                animate(backdrop.floatValue,if(open)1f else 0f,animationSpec=if(open)panelSpring() else panelDismiss()){
                    value,_->backdrop.floatValue=value
                }
                if(!open)visible.value=false
            }
        }
        LaunchedEffect(showing){
            if(showing)settle(true) else {
                motion?.cancel()
                if(ownsFocus)focusManager.clearFocus(force=true)
                backdrop.floatValue=0f;extra=0f;handingOff=false;reveal.floatValue=1f;listMotion?.finish()
                query="";searching=false
            }
        }
        DisposableEffect(backdrop){onDispose {backdrop.floatValue=0f;reveal.floatValue=1f;listMotion?.finish()}}
        val close={if(!handingOff){keyboard?.hide();settle(false)}}
        fun stopSearch(){query="";searching=false;keyboard?.hide()}
        val backProgress=rememberBackPreview(showing){if(searching)stopSearch() else close()}
        val focus=remember {FocusRequester()}
        LaunchedEffect(showing){if(showing)focus.requestFocus()}
        BoxWithConstraints(Modifier.fillMaxSize()
            .onFocusChanged {ownsFocus=it.hasFocus}
            .focusProperties {onExit={if(visible.value)cancelFocusChange()}}.focusGroup()){
            val ime=WindowInsets.ime.asPaddingValues().calculateBottomPadding()
            val height=minOf((maxHeight-ime).coerceAtLeast(0.dp),if(maxHeight<480.dp)minOf(320.dp,maxHeight*.8f) else maxHeight/2)
            val heightPx=with(LocalDensity.current){height.toPx().coerceAtLeast(1f)}
            val density=LocalDensity.current
            val remaining=with(density){(maxHeight-ime-height).toPx().coerceAtLeast(0f)}
            fun enter(){
                if(handingOff)return
                motion?.cancel();handingOff=true;keyboard?.hide()
                val startProgress=if(listMotion?.active==true)reveal.floatValue else 0f
                if(listMotion?.active!=true)listMotion?.start(previewPage,currentTree,currentIndex)
                val start=extra
                reveal.floatValue=startProgress
                expand()
                motion=scope.launch {
                    animate(0f,1f,animationSpec=panelSpring()){v,_->
                        val progress=v.coerceIn(0f,1f)
                        extra=start+(remaining-start)*progress
                        reveal.floatValue=startProgress+(1f-startProgress)*progress
                    }
                    reveal.floatValue=1f
                    visible.value=false;listMotion?.finish()
                }
            }
            fun drag(delta:Float){
                if(handingOff)return
                val position=(backdrop.floatValue*heightPx+extra+delta).coerceIn(0f,heightPx+remaining)
                backdrop.floatValue=(position/heightPx).coerceAtMost(1f)
                extra=(position-heightPx).coerceAtLeast(0f)
                if(remaining>0f && (extra>0f || listMotion?.active==true)){
                    if(listMotion?.active!=true)listMotion?.start(previewPage,currentTree,currentIndex)
                    reveal.floatValue=(extra/remaining).coerceIn(0f,1f)
                }
            }
            fun release(velocity:Float){
                if(handingOff)return
                if(extra>=threshold*1.7f || (extra>threshold*.4f && velocity>600f))enter()
                else settle(backdrop.floatValue>1f-threshold/heightPx && velocity >= -600f)
            }
            val dragArea=Modifier.draggable(rememberDraggableState {delta->drag(delta)},Orientation.Vertical,
                onDragStarted={if(!handingOff)motion?.cancel()},onDragStopped={release(it)})
            val handlePull by rememberUpdatedState<(Float)->Unit> {delta->drag(delta)}
            val finishPull by rememberUpdatedState<(Float)->Unit> {speed->release(speed)}
            val scrollPull=remember {
                object:NestedScrollConnection{
                    override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset{
                        if(source!=NestedScrollSource.UserInput || extra<=0f || available.y>=0f)return Offset.Zero
                        val consumed=available.y.coerceAtLeast(-extra)
                        handlePull(consumed);return Offset(0f,consumed)
                    }
                    override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
                        if(source!=NestedScrollSource.UserInput || available.y<=0f)return Offset.Zero
                        handlePull(available.y);return Offset(0f,available.y)
                    }
                    override suspend fun onPreFling(available:Velocity):Velocity{
                        if(extra<=0f)return Velocity.Zero
                        finishPull(available.y);return Velocity(0f,available.y)
                    }
                }
            }
            val compact=height<240.dp
            fun handoffAlpha()=if(handingOff || listMotion?.active==true)((1f-reveal.floatValue)/.78f).coerceIn(0f,1f) else 1f
            val veil=MaterialTheme.colorScheme.scrim
            Box(Modifier.fillMaxSize().graphicsLayer {compositingStrategy=androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha; alpha=handoffAlpha()*backdrop.floatValue*(1f-kotlin.math.abs(backProgress.floatValue))}.background(veil.copy(alpha=.32f))
                .clickable(interactionSource=remember { MutableInteractionSource() },indication=null,onClick=close)
                .semantics {contentDescription="关闭目录"})
            val settled by remember(backdrop,backProgress){derivedStateOf {extra==0f && backdrop.floatValue==1f && backProgress.floatValue==0f}}
            FloatingPanel(Modifier.widthIn(max=top.yukonga.miuix.kmp.layout.BottomSheetDefaults.maxWidth).fillMaxWidth().height(height+with(density){extra.toDp()}).align(Alignment.TopCenter)
                .graphicsLayer {alpha=handoffAlpha();translationY=-(1f-backdrop.floatValue*(1f-kotlin.math.abs(backProgress.floatValue)))*heightPx}
                .semantics {paneTitle=if(files)"项目目录" else "工作区变更"},settled=settled,cacheContent=true,
                shape=RoundedCornerShape(bottomStart=top.yukonga.miuix.kmp.layout.BottomSheetDefaults.cornerRadius,
                    bottomEnd=top.yukonga.miuix.kmp.layout.BottomSheetDefaults.cornerRadius)) {
                Column(Modifier.focusRequester(focus).focusable().fillMaxSize()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))){
                    val headingExit=Modifier.graphicsLayer {
                        if(handingOff || listMotion?.active==true){
                            val p=(reveal.floatValue/.45f).coerceIn(0f,1f)
                            alpha=1f-p;translationY=-12.dp.toPx()*p
                        }
                    }
                    Box(dragArea.then(headingExit)){
                        val detail=if(deviceContent!=null)null else if(files)directory.ifEmpty {"项目根目录"} else tree?.let {it.branch+" · "+it.changes.size+" 个文件"}
                        val title=if(deviceContent!=null){if(files)"设备文件" else "项目变更"}else if(files)"项目目录" else "工作区变更"
                        WorkspacePanelHeader(title,detail.takeUnless {compact}){
                            if(deviceContent==null && files){
                                ActionIcon(if(searching)"back" else "search",if(searching)"结束文件搜索" else "搜索项目文件"){
                                    if(searching)stopSearch() else searching=true
                                }
                                ActionIcon("plus","新建文件"){close();create()}
                            }else if(deviceContent==null)ActionIcon("redo","刷新变更"){refresh++}
                            ActionIcon("down",if(files)"展开文件页面" else "展开 Git 页面"){enter()}
                        }
                    }
                    PanelSwap(searching,Modifier.fillMaxWidth().then(headingExit).padding(horizontal=16.dp)){showSearch->
                        if(showSearch){
                            AideInput(query,{query=it},Modifier.fillMaxWidth().focusRequester(searchFocus),
                                hint="搜索项目文件",clearable=true)
                            LaunchedEffect(Unit){searchFocus.requestFocus();keyboard?.show()}
                        }else top.yukonga.miuix.kmp.basic.TabRowWithContour(listOf("文件",if(deviceContent!=null)"变更" else "Git"),if(files)0 else 1,
                            onTabSelected={selectMode(if(it==0)"文件" else "Git")},
                            modifier=Modifier.fillMaxWidth(),height=44.dp)
                    }
                    PanelSwap(files,Modifier.fillMaxWidth().weight(1f).nestedScroll(scrollPull),direction={_,to->if(to)-1 else 1}){filePreview->
                        if(deviceContent!=null){
                            if(showing)deviceContent(!filePreview)
                        }else if(!filePreview){
                            GitChangesPreview(tree?.changes,gitError){change->showDiff(change);close()}
                        }else{
                            val listState=rememberLazyListState((entries.indexOf(current)-1).coerceAtLeast(0))
                            LaunchedEffect(index!=null,query){
                                if(index!=null)listState.scrollToItem(if(query.isEmpty())(entries.indexOf(current)-1).coerceAtLeast(0) else 0)
                            }
                            LazyColumn(Modifier.fillMaxSize().graphicsLayer {
                                if(listMotion?.mode=="文件")alpha=(1f-reveal.floatValue*1.6f).coerceIn(0f,1f)
                            },state=listState,contentPadding=PaddingValues(horizontal=12.dp,vertical=6.dp)) {
                                if(entries.isEmpty())item {Text(if(index==null)"正在读取目录…" else if(query.isNotBlank())"没有匹配的文件" else "目录为空",Modifier.padding(12.dp))}
                                items(entries,key={it}){entry->
                                    val folder=entry in folders
                                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                                        if(folder){
                                            val collapsing=entry in visibleDirs
                                            visibleDirs=if(collapsing)visibleDirs-entry else visibleDirs+entry
                                            browse(if(collapsing)entry.substringBeforeLast('/',"") else entry)
                                        }
                                        else {open(entry);close()}
                                    }.background(if(entry==current && files)MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                        .heightIn(min=40.dp).padding(start=4.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically){
                                        if(query.isBlank())TreeGuides(entry,index)
                                        Box(Modifier.width(16.dp),contentAlignment=Alignment.Center){
                                            if(folder && entry in visibleDirs && query.isBlank()){
                                                val guide=MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.42f)
                                                androidx.compose.foundation.Canvas(Modifier.size(16.dp,40.dp)){
                                                    val x=6.dp.toPx()
                                                    drawLine(guide,Offset(x,size.height/2+7.dp.toPx()),Offset(x,size.height),1.dp.toPx())
                                                }
                                            }
                                            if(folder)Glyph(if(entry in visibleDirs)"down" else "right",12)
                                        }
                                        MovingFileLabel(entry,folder,true,Modifier.weight(1f),showPath=query.isNotBlank())
                                        if(!folder){
                                            val change=changeMap[entry]
                                            if(change!=null){
                                                change.index?.let {GitStatusMark(it,"暂存区")}
                                                change.worktree?.let {GitStatusMark(it,"工作区")}
                                            }else if(tree?.tracked?.contains(entry)==true)GitStatusMark("已跟踪")
                                            else if(tree?.ignored?.let {ignored->entry in ignored || parents(entry).any {it in ignored}}==true)GitStatusMark("已忽略")
                                        }
                                        if(entry==current && files)Glyph("check",16,tint=MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                    if(listMotion?.active==true)Spacer(Modifier.height(with(density){extra.toDp()}))
                    PanelHandle("收起目录",dragArea,close)

                }
            }
        }
    }
}


@Composable private fun TreeGuides(path:String,index:DirectoryIndex?){
    val chain=remember(path){(parents(path)+path).takeLast(8)}
    val color=MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.42f)
    androidx.compose.foundation.Canvas(Modifier.width((chain.size*12).dp).height(40.dp)){
        val step=12.dp.toPx()
        val stroke=1.dp.toPx()
        chain.forEachIndexed {i,part->
            val x=(i+.5f)*step
            val last=part in index?.lastChildren.orEmpty()
            if(i==chain.lastIndex){
                drawLine(color,Offset(x,0f),Offset(x,if(last)size.height/2 else size.height),stroke)
                drawLine(color,Offset(x,size.height/2),Offset(size.width,size.height/2),stroke)
            }else if(!last)drawLine(color,Offset(x,0f),Offset(x,size.height),stroke)
        }
    }
}
