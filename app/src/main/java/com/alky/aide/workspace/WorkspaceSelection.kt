package com.alky.aide

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class SelectionPurpose { Attach, Monitor, Inject }

/** A temporary view of an existing browser. Navigation here never changes the
 * working directory or the file open in the editor. Only Confirm edits the draft. */
@Stable internal class WorkspaceSelection(
    start:String,val initial:List<ChatAttachment>,private val touch:InteractionHaptics?,val purpose:SelectionPurpose,private val close:()->Unit
){
    var directory by mutableStateOf(start)
    val paths=initial.filter {purpose==SelectionPurpose.Attach}.map {it.path}.distinct().toMutableStateList()
    var reading by mutableStateOf(false)
    var error by mutableStateOf("")
    fun contains(path:String)=path in paths
    fun toggle(path:String){
        if(reading)return
        error=""
        if(paths.remove(path))touch?.play(TouchCue.Off)
        else {paths.add(path);touch?.play(TouchCue.On)}
    }
    fun cancel()=close()

    suspend fun collect(ws:Workspace,journal:DeviceJournal?,draft:Pair<String,String>?,
        allowed:(String)->Boolean):List<ChatAttachment>{
        val existing=initial.associateBy {it.path}
        return paths.toList().map {name->
            try {
                check(allowed(name)){"当前权限不允许读取此文件"}
                withContext(Dispatchers.IO){
                    val text=if(name==draft?.first)draft.second else journal?.text(name) ?: ws.readSource(name)
                    // A selected range must never silently expand to the entire file.
                    existing[name]?.takeIf {it.label!=name}?.also {it.excerpt(text)} ?: ChatAttachment.capture(name,text)
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){
                val message=if(e is java.nio.charset.CharacterCodingException)"请选择 UTF-8 文本文件"
                    else e.localizedMessage ?: "文件不可用，请重新选择"
                throw IllegalArgumentException(name.substringAfterLast('/')+" · "+message,e)
            }
        }
    }
}

@Composable internal fun WorkspaceSelectionPage(
    selection:WorkspaceSelection?,ws:Workspace,journal:DeviceJournal?,revision:Int,background:Modifier,
    draft:Pair<String,String>?,refresh:()->Unit,monitored:MonitoredFiles?,members:List<String>,
    allowed:(String)->Boolean,accept:(WorkspaceSelection,List<ChatAttachment>)->Unit
){
    PanelSwap(selection,Modifier.fillMaxSize(),direction={_,next->if(next==null)-1 else 1},fixedSize=true){current->
        if(current==null)return@PanelSwap
        val active=current===selection
        val colors=MiuixTheme.colorScheme
        val scope=rememberCoroutineScope()
        val touch=LocalTouch.current
        val adding=current.purpose==SelectionPurpose.Monitor
        val injecting=current.purpose==SelectionPurpose.Inject
        val ready=active && !current.reading && (current.paths.isNotEmpty() ||
            current.purpose==SelectionPurpose.Attach && current.initial.isNotEmpty())
        val latestAccept by rememberUpdatedState(accept)
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).then(background)
            .padding(horizontal=workspaceGutter()).padding(bottom=WorkbenchGap),
            verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            Row(Modifier.fillMaxWidth().heightIn(min=ProjectBarHeight),verticalAlignment=Alignment.CenterVertically){
                ActionIcon("close","取消选择",!adding || !current.reading){current.cancel()}
                Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally){
                    Text(if(adding)"添加监控文件" else if(injecting)"选择文件加入对话" else "选择工作区文件",
                        style=workspaceTitle(),color=colors.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
                    ChatSwap(when{
                        current.reading->"正在检查文件…"
                        current.paths.isEmpty() && adding->"仅记录位置，不发送内容"
                        current.paths.isEmpty() && injecting->"仅将所选文本加入草稿"
                        current.paths.isEmpty()->"可跨目录多选文本文件"
                        else->"已选 "+current.paths.size+" 个文件"
                    },align=Alignment.Center){Text(it,style=workspaceMeta(),color=colors.onSurfaceVariantSummary,maxLines=1,overflow=TextOverflow.Ellipsis)}
                }
                WorkbenchIcon("check","确认选择",ready,prominent=true){
                    if(!ready || current.reading)return@WorkbenchIcon
                    current.reading=true
                    current.error=""
                    scope.launch {
                        try {
                            if(adding){
                                val selected=current.paths.toList()
                                withContext(Dispatchers.IO){requireNotNull(monitored).add(selected)}
                                latestAccept(current,emptyList())
                            }else{
                                if(injecting)check(current.paths.all {it in members}){"监控集合已变化，请重新选择"}
                                val files=current.collect(ws,journal,draft,allowed)
                                latestAccept(current,if(injecting)(current.initial+files).distinctBy {it.path} else files)
                            }
                            touch?.play(TouchCue.Detent)
                        }catch(cancel:CancellationException){throw cancel}
                        catch(e:Exception){current.error=e.localizedMessage ?: "未能读取文件"}
                        finally{current.reading=false}
                    }
                }
            }
            ChatSlot(current.paths.toList().takeIf {it.isNotEmpty()}){paths->
                val scroll=rememberLazyListState()
                LaunchedEffect(paths.last()){scroll.animateScrollToItem(paths.lastIndex)}
                LazyRow(Modifier.fillMaxWidth(),scroll,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    items(paths,key={it}){name->
                        Box(Modifier.animateItem().widthIn(max=210.dp)){
                            ChatChip("file",name.substringAfterLast('/'),"取消选择 "+name,
                                name.substringBeforeLast('/',"").substringAfterLast('/')){current.toggle(name)}
                        }
                    }
                }
            }
            ChatSlot(current.error.takeIf {it.isNotEmpty()}){error->
                Text(error,Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer,RoundedCornerShape(14.dp))
                    .padding(horizontal=14.dp,vertical=10.dp),style=workspaceMeta(),color=MaterialTheme.colorScheme.onErrorContainer,
                    maxLines=3,overflow=TextOverflow.Ellipsis)
            }
            val visit:(String)->Unit={current.directory=it}
            if(journal!=null){
                val switchable=!adding && !injecting && members.isNotEmpty()
                var tracked by remember(current){mutableStateOf(injecting)}
                if(switchable)TabRowWithContour(listOf("设备文件","监控文件"),if(tracked)1 else 0,
                    onTabSelected={tracked=it==1;touch?.play(TouchCue.Detent)},modifier=Modifier.fillMaxWidth(),height=42.dp)
                PanelSwap(injecting || switchable && tracked,Modifier.weight(1f).fillMaxWidth(),
                    direction={_,next->if(next)1 else -1},fixedSize=true){collection->
                    if(collection){
                        val back=rememberBackPreview(active){current.cancel()}
                        var query by remember {mutableStateOf("")}
                        val filtered=remember(members,query){if(query.isBlank())members else members.filter {it.contains(query,true)}}
                        Column(Modifier.fillMaxSize().backPreview(back)){
                            if(members.size>6)AideInput(query,{query=it},Modifier.fillMaxWidth().padding(bottom=6.dp),
                                hint="筛选监控文件",icon="search",clearable=true)
                            LazyColumn(Modifier.fillMaxSize()){
                                if(filtered.isEmpty())item {WorkspaceEmpty("search","没有匹配的文件","可尝试更短的名称")}
                                items(filtered,key={it}){path->
                                    DeviceRow("file",path.substringAfterLast('/'),path.deviceParent().deviceLabel(emptyMap()),
                                        false,checked=current.contains(path),enabled=!current.reading){current.toggle(path)}
                                }
                            }
                        }
                    }else DevicePanel(journal,false,false,current.directory,"",revision,current.reading,
                        navigate=visit,open=current::toggle,showDiff={},changed=refresh,
                        active=active && !(adding && current.reading),editor=current::cancel,selection=current)
                }
            }else WorkspaceFilesPage(ws,"",current.directory,revision,!active,goTo=visit,
                open={name,_->current.toggle(name)},create={},changed={_,_->},editor=current::cancel,selection=current)
        }
    }
}
