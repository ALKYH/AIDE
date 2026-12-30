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
                check(allowed(name)){uiString(R.string.work_read_access_denied)}
                withContext(Dispatchers.IO){
                    val text=if(name==draft?.first)draft.second else journal?.text(name) ?: ws.readSource(name)
                    // A selected range must never silently expand to the entire file.
                    existing[name]?.takeIf {it.label!=name}?.also {it.excerpt(text)} ?: ChatAttachment.capture(name,text)
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){
                val message=if(e is java.nio.charset.CharacterCodingException)uiString(R.string.work_choose_utf8_file)
                    else e.localizedMessage?.let(::workError) ?: uiString(R.string.work_file_unavailable_choose_another)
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
                ActionIcon("close",uiString(R.string.work_clear_selection),!adding || !current.reading){current.cancel()}
                Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally){
                    Text(if(adding)uiString(R.string.work_add_tracked_files) else if(injecting)uiString(R.string.work_add_files_to_chat) else uiString(R.string.work_select_workspace_files),
                        style=workspaceTitle(),color=colors.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
                    ChatSwap(when{
                        current.reading->uiString(R.string.work_checking_files)
                        current.paths.isEmpty() && adding->uiString(R.string.work_only_paths_are_recorded_contents_stay)
                        current.paths.isEmpty() && injecting->uiString(R.string.work_only_selected_text_goes_into_the)
                        current.paths.isEmpty()->uiString(R.string.work_select_text_files_across_folders)
                        else->uiString(R.string.work_files_selected, current.paths.size)
                    },align=Alignment.Center){Text(it,style=workspaceMeta(),color=colors.onSurfaceVariantSummary,maxLines=1,overflow=TextOverflow.Ellipsis)}
                }
                WorkbenchIcon("check",uiString(R.string.work_confirm_selection),ready,prominent=true){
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
                                if(injecting)check(current.paths.all {it in members}){uiString(R.string.work_tracked_files_changed_select_again)}
                                val files=current.collect(ws,journal,draft,allowed)
                                latestAccept(current,if(injecting)(current.initial+files).distinctBy {it.path} else files)
                            }
                            touch?.play(TouchCue.Detent)
                        }catch(cancel:CancellationException){throw cancel}
                        catch(e:Exception){current.error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_read_file)}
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
                            ChatChip("file",name.substringAfterLast('/'),uiString(R.string.work_deselect)+name,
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
                if(switchable)TabRowWithContour(listOf(uiString(R.string.work_device_files),uiString(R.string.work_tracked_files)),if(tracked)1 else 0,
                    onTabSelected={tracked=it==1;touch?.play(TouchCue.Detent)},modifier=Modifier.fillMaxWidth(),height=42.dp)
                PanelSwap(injecting || switchable && tracked,Modifier.weight(1f).fillMaxWidth(),
                    direction={_,next->if(next)1 else -1},fixedSize=true){collection->
                    if(collection){
                        val back=rememberBackPreview(active){current.cancel()}
                        var query by remember {mutableStateOf("")}
                        val filtered=remember(members,query){if(query.isBlank())members else members.filter {it.contains(query,true)}}
                        Column(Modifier.fillMaxSize().backPreview(back)){
                            if(members.size>6)AideInput(query,{query=it},Modifier.fillMaxWidth().padding(bottom=6.dp),
                                hint=uiString(R.string.work_filter_tracked_files),icon="search",clearable=true)
                            LazyColumn(Modifier.fillMaxSize()){
                                if(filtered.isEmpty())item {WorkspaceEmpty("search",uiString(R.string.work_no_matching_files),uiString(R.string.work_try_a_shorter_name))}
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
