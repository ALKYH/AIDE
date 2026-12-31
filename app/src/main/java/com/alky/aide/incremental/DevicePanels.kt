package com.alky.aide

import android.app.Activity
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Checkbox

@Composable internal fun DevicePanel(journal:DeviceJournal,git:Boolean,compact:Boolean,directory:String,
    current:String,revision:Int,busy:Boolean,navigate:(String)->Unit,open:(String)->Unit,
    showDiff:(DeviceChange)->Unit,changed:()->Unit,modifier:Modifier=Modifier,active:Boolean=true,editor:()->Unit={},
    changePage:MutableState<DeviceChangePage>?=null,liveTurn:String?=null,selection:WorkspaceSelection?=null,monitor:MonitorActions?=null){
    key(journal,git){
        if(git)DeviceChanges(journal,compact,revision,busy,open,showDiff,changed,modifier,active,editor,changePage,liveTurn,monitor)
        else DeviceBrowser(journal,compact,directory,current,revision,busy,navigate,open,changed,modifier,active,editor,selection)
    }
}

private val browserDate=DateTimeFormatter.ofPattern("MM-dd HH:mm")
internal fun deviceDate(millis:Long)=if(millis<=0)"" else browserDate.format(
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

internal fun String.deviceParent()=substringBeforeLast('/',"")
internal fun String.deviceLabel(roots:Map<String,String>):String{
    val root=substringBefore('/')
    return (roots[root] ?: when(root){"home"->uiString(R.string.work_working_folder);"primary"->uiString(R.string.work_internal_storage);else->root})+removePrefix(root)
}

@Composable internal fun DeviceSection(title:String,detail:String=""){
    val colors=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start=12.dp,end=12.dp,top=12.dp,bottom=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
        Text(title,Modifier.weight(1f).semantics { heading() },style=workspaceMeta(),fontWeight=FontWeight.SemiBold,color=colors.primary,
            maxLines=1,overflow=TextOverflow.Ellipsis)
        if(detail.isNotEmpty())Text(detail,style=workspaceMeta(),color=colors.onSurfaceVariant,maxLines=1)
    }
}

@Composable internal fun DeviceNotice(message:String){
    Text(message,Modifier.padding(horizontal=12.dp,vertical=10.dp),style=workspaceMeta(),
        color=MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable internal fun DeviceRetry(title:String,detail:String,retry:()->Unit){
    val colors=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role=Role.Button,onClickLabel=uiString(R.string.work_retry),onClick=retry)
        .heightIn(min=56.dp).padding(start=12.dp,end=16.dp,top=8.dp,bottom=8.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        WorkspaceIcon("warning",tint=colors.error)
        Column(Modifier.weight(1f)){
            Text(title,style=workspaceBody(),color=colors.onSurface)
            Text(detail,style=workspaceMeta(),color=colors.onSurfaceVariant)
        }
        Glyph("refresh",18,tint=colors.primary)
    }
}

/** Shared touch targets for the compact sheet and the full file and history pages. */
@Composable internal fun DeviceRow(icon:String,title:String,summary:String,compact:Boolean,modifier:Modifier=Modifier,
    selected:Boolean=false,mark:String="",warning:Boolean=false,stamp:String="",
    choices:(()->List<WorkbenchChoice>)?=null,checked:Boolean?=null,enabled:Boolean=true,click:()->Unit){
    var menu by remember(choices!=null) {mutableStateOf(false)}
    val touch=LocalTouch.current
    val palette=MaterialTheme.colorScheme
    var menuUsed by remember {mutableStateOf(false)}
    fun expand(){menuUsed=true;menu=true;touch?.play(TouchCue.Open)}
    val highlighted=checked ?: selected
    val action=if(checked!=null)Modifier.toggleable(checked,enabled=enabled,role=Role.Checkbox,onValueChange={click()})
        else Modifier.semantics {if(highlighted)this.selected=true}.combinedClickable(enabled=enabled,onLongClickLabel=if(choices!=null)uiString(R.string.work_item_actions) else null,
            onLongClick=if(choices==null)null else { {expand()} },onClick=click)
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(if(highlighted)palette.primary.copy(.10f) else Color.Transparent)
        .then(action)
        .heightIn(min=when{stamp.isNotEmpty()->60.dp;compact->48.dp;else->56.dp}).padding(start=12.dp,end=2.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        if(icon=="files" || icon=="file")WorkspaceFileIcon(title,icon=="files",compact=compact)
        else WorkspaceIcon(icon,compact=compact,tint=if(enabled && icon!="warning")palette.primary else palette.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(vertical=5.dp)){
            Text(title,style=workspaceBody(),maxLines=1,overflow=TextOverflow.MiddleEllipsis,
                color=when{
                    !enabled->palette.onSurfaceVariant
                    highlighted->palette.primary
                    else->palette.onSurface
                })
            if(summary.isNotEmpty())Text(summary,style=workspaceMeta(),maxLines=1,
                color=if(warning)palette.error else palette.onSurfaceVariant,overflow=TextOverflow.Ellipsis)
        }
        if(stamp.isNotEmpty())Column(horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.spacedBy(2.dp)){
            GitStatusMark(mark)
            Text(stamp,style=workspaceMeta(),maxLines=1,color=palette.onSurfaceVariant)
        }else if(mark.isNotEmpty())GitStatusMark(mark)
        if(checked==null && selected)Glyph("check",15,tint=palette.primary)
        if(checked!=null)Box(Modifier.width(48.dp),contentAlignment=Alignment.Center){
            Checkbox(state=ToggleableState(checked),onClick=null,enabled=enabled,modifier=Modifier.clearAndSetSemantics {})
        } else if(choices!=null)Box{
            ActionIcon("more",uiString(R.string.work_actions_for)+title){expand()}
            if(menuUsed)WorkbenchMenu(menu,{menu=false},choices(),alignEnd=true)
        } else if(enabled)Box(Modifier.width(48.dp),contentAlignment=Alignment.Center){Glyph("right",16,tint=palette.onSurfaceVariant)}
    }
}

private val orderNames=listOf("名称","修改时间","大小")
private fun browseOrder(order:Int):Comparator<DeviceEntry>{
    val byType=compareByDescending<DeviceEntry> {it.directory}
    val byValue=when(order){
        1->byType.thenByDescending {it.modified}
        2->byType.thenByDescending {it.size}
        else->byType
    }
    return byValue.thenBy(String.CASE_INSENSITIVE_ORDER){it.name}.thenBy {it.path}
}

// When a file moves, earlier records for the old name must not offer a dead shortcut.
private fun DeviceJournal.recentFiles(limit:Int):List<DeviceChange>{
    val seen=mutableSetOf<String>()
    return buildList {
        for(change in recent(80)){
            if(change.state!="applied")continue
            if(change.previousPath.isNotBlank())seen.add(change.previousPath)
            if(seen.add(change.path) && change.kind!="D" && !change.directory)add(change)
            if(size==limit)break
        }
    }
}

private data class Listing(val rows:List<DeviceEntry>,val recent:List<DeviceChange>,val error:String?=null)

@Composable private fun DeviceBrowser(journal:DeviceJournal,compact:Boolean,directory:String,current:String,revision:Int,
    busy:Boolean,navigate:(String)->Unit,open:(String)->Unit,changed:()->Unit,modifier:Modifier,active:Boolean,editor:()->Unit,
    selection:WorkspaceSelection?=null){
    val selecting=selection!=null
    val files=journal.files
    val ws=files.ws
    var refresh by remember {mutableIntStateOf(0)}
    var order by rememberSaveable {mutableIntStateOf(0)}
    var searching by rememberSaveable {mutableStateOf(false)}
    var query by rememberSaveable {mutableStateOf("")}
    var menu by remember(selecting) {mutableStateOf(false)}
    var error by remember {mutableStateOf("")}
    var task by remember(selecting) {mutableStateOf<BrowserTask?>(null)}
    var clipboard by remember(selecting) {mutableStateOf<BrowserClip?>(null)}
    var waiting by remember {mutableStateOf(false)}
    val locked=busy || waiting
    val scope=rememberCoroutineScope()
    val remembered=remember {mutableMapOf<String,Pair<Int,Int>>()}
    var roots by remember {mutableStateOf(emptyList<DeviceEntry>())}
    val known=remember {mutableStateMapOf<String,Boolean>()}
    val labels=remember(roots){roots.associate {it.path to it.displayName()}}
    var pins by pref(ws.preferences,"device.favorites","")
    val favorites=remember(pins){pins.lines().filter {it.isNotBlank()}.distinct()}
    fun pin(path:String){
        val next=if(path in favorites)favorites-path else listOf(path)+favorites
        pins=next.joinToString("\n")
    }
    val home=directory.isEmpty()
    val root=roots.find {it.path==directory.substringBefore('/')}
    val canCreate=!home && root?.available!=false && (known[directory] ?: root?.writable ?: false)
    var showRoot by remember(selecting) {mutableStateOf(false)}
    val access=if(selecting)DeviceMode.STANDARD else rememberDirectoryMode()
    if(showRoot && access!=DeviceMode.STANDARD)RootBrowser(access){showRoot=false}
    fun visit(path:String){
        searching=false;query="";error=""
        navigate(path)
    }
    fun runOperation(work:suspend ()->Unit){
        if(waiting)return
        waiting=true
        error=""
        scope.launch {
            try{work()}catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_location_unavailable)}
            finally{waiting=false}
        }
    }
    val grant=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val intent=result.data
        val uri=intent?.data
        if(result.resultCode==Activity.RESULT_OK && intent!=null && uri!=null)runOperation {
            val granted=withContext(Dispatchers.IO){files.grant(uri,intent.flags)}
            refresh++;changed();visit(granted)
        }
    }
    fun addRoot(volume:String?=null){
        val initial=volume?.let {id->
            runCatching {ws.context.getSystemService(android.os.storage.StorageManager::class.java)?.storageVolumes
                ?.firstOrNull {if(it.isPrimary)id=="primary" else id=="volume-"+it.uuid}
                ?.createOpenDocumentTreeIntent()}.getOrNull()
        }
        val request=(initial ?: Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        runCatching {grant.launch(request)}.onFailure {error=uiString(R.string.work_no_system_file_picker_available)}
    }
    fun chooseSource(entry:DeviceEntry,action:BrowserAction)=runOperation {
        val bytes=withContext(Dispatchers.IO){checkNotNull(files.read(entry.path)){uiString(R.string.work_file_moved_or_deleted)}}
        clipboard=BrowserClip(entry,action,bytes)
    }
    val back=rememberBackPreview(!compact && active && task==null && !showRoot){
        when {
            searching->{searching=false;query=""}
            selection!=null->selection.cancel()
            !home->visit(directory.deviceParent())
            clipboard!=null->clipboard=null
            else->editor()
        }
    }
    // Volumes, tree grants and directory contents may all have changed in
    // Settings or a different file manager while this app was in background.
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,files){
        var background=false
        val observer=LifecycleEventObserver {_,event->
            if(event==Lifecycle.Event.ON_PAUSE)background=true
            if(event==Lifecycle.Event.ON_RESUME && background){
                background=false
                known.clear()
                refresh++
            }
        }
        lifecycle.addObserver(observer)
        onDispose {lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(files,refresh,revision){
        try{roots=withContext(Dispatchers.IO){files.list("")}}
        catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_storage_unavailable)}
    }
    Column(modifier.fillMaxSize().backPreview(back)){
        val header:@Composable ()->Unit={
            Row(Modifier.fillMaxWidth().padding(start=if(home)7.dp else 2.dp,end=2.dp,top=2.dp,bottom=2.dp),verticalAlignment=Alignment.CenterVertically){
                if(!home)ActionIcon("up",uiString(R.string.work_parent_folder)){visit(directory.deviceParent())}
                WorkspaceBreadcrumbs(directory,labels,::visit,Modifier.weight(1f))
                ActionIcon(if(searching)"back" else "search",uiString(R.string.work_filter_folder)){searching=!searching;query=""}
                if(!selecting)Box{
                    ActionIcon("plus",uiString(R.string.work_new_item_or_location),!locked){menu=true}
                    WorkbenchMenu(menu,{menu=false},buildList {
                        if(!home){
                            add(WorkbenchChoice(uiString(R.string.work_new_file),canCreate){task=BrowserTask(BrowserAction.Create,directory)})
                            add(WorkbenchChoice(uiString(R.string.work_new_folder),canCreate){task=BrowserTask(BrowserAction.Mkdir,directory)})
                        }
                        add(WorkbenchChoice(uiString(R.string.work_grant_folder_access)){addRoot()})
                        if(access!=DeviceMode.STANDARD)add(WorkbenchChoice(access.title+uiString(R.string.work_browse_root)){showRoot=true})
                    },alignEnd=true)
                }
                ActionIcon("refresh",uiString(R.string.work_refresh_folder)){refresh++;error=""}
            }
            PanelExpansion(searching){
                val focus=remember {FocusRequester()}
                AideInput(query,{query=it},Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=5.dp)
                    .focusRequester(focus),hint=uiString(R.string.work_filter_folder),icon="search",clearable=true)
                LaunchedEffect(Unit){if(active)focus.requestFocus()}
            }
        }
        if(compact)header() else WorkspaceSurface {header()}
        PanelExpansion(!selecting && clipboard!=null){
            clipboard?.let {clip->
                Row(Modifier.fillMaxWidth().padding(start=12.dp,end=2.dp),verticalAlignment=Alignment.CenterVertically){
                    WorkspaceFileIcon(clip.entry.name,false,Modifier.padding(end=10.dp),compact=true)
                    Text(clip.entry.name,Modifier.weight(1f),style=workspaceBody(),maxLines=1,overflow=TextOverflow.MiddleEllipsis)
                    WorkbenchButton({task=BrowserTask(clip.action,directory,clip.entry,clip.bytes)},enabled=canCreate && !locked){
                        Text(if(clip.action==BrowserAction.Copy)uiString(R.string.work_copy_here) else uiString(R.string.work_move_here))
                    }
                    ActionIcon("close",uiString(R.string.work_cancel_file_operation)){clipboard=null}
                }
            }
        }
        if(error.isNotEmpty())DeviceRetry(uiString(R.string.work_action_incomplete),error){refresh++;error=""}
        if(waiting)DeviceNotice(uiString(R.string.work_reading))
        PanelSwap(directory,Modifier.fillMaxWidth().weight(1f),direction={old,new->if(new.length>old.length)1 else -1},fixedSize=true){path->
            var page by remember(path){mutableStateOf<Listing?>(null)}
            val atHome=path.isEmpty()
            LaunchedEffect(path,order,revision,refresh,if(atHome)roots else null){
                page=try{
                    if(atHome)withContext(Dispatchers.IO){Listing(roots,journal.recentFiles(if(compact)3 else 8))}
                    else runInterruptible(Dispatchers.IO){
                        val entries=files.list(path)
                        Listing(if(order==0)entries else entries.sortedWith(browseOrder(order)),emptyList())
                    }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){Listing(emptyList(),emptyList(),e.localizedMessage?.let(::workError) ?: uiString(R.string.work_folder_unavailable))}
            }
            val data=page
            if(data==null)DeviceNotice(uiString(R.string.work_loading_folder))
            else {
                val initial=remember {remembered[path]}
                val list=rememberLazyListState(initial?.first ?: 0, initial?.second ?: 0)
                DisposableEffect(path){onDispose {
                    if(remembered.size>=48)remembered.remove(remembered.keys.first())
                    remembered[path]=list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
                }}
                var sortMenu by remember {mutableStateOf(false)}
                val filtered=remember(query,data){if(query.isEmpty())data.rows else data.rows.filter {it.displayName().contains(query,true)}}
                LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(top=if(compact)0.dp else WorkbenchGap,bottom=if(compact)6.dp else LocalDockInset.current+64.dp)){
                    if(data.error!=null)item {DeviceRetry(uiString(R.string.work_reload_folder),data.error){refresh++}}
                    else {
                        if(!atHome && !compact)item{
                            Row(Modifier.fillMaxWidth().padding(start=12.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically){
                                Text(uiString(R.string.work_item_count, filtered.size)+if(canCreate)"" else uiString(R.string.work_read_only),Modifier.weight(1f),
                                    color=MaterialTheme.colorScheme.onSurfaceVariant,style=workspaceMeta())
                                Box {
                                    WorkbenchButton({sortMenu=true}){
                                        Text(workLabel(orderNames[order]),style=workspaceMeta())
                                        Spacer(Modifier.width(5.dp));Glyph("down",14)
                                    }
                                    WorkbenchMenu(sortMenu,{sortMenu=false},orderNames.mapIndexed {index,name->
                                        WorkbenchChoice(workLabel(name),selected=index==order){order=index}
                                    },alignEnd=true)
                                }
                            }
                        }
                        if(filtered.isEmpty())item {
                            if(query.isNotBlank())WorkspaceEmpty("search",uiString(R.string.work_no_matching_items),uiString(R.string.work_try_a_shorter_name))
                            else if(!atHome)WorkspaceEmpty("files",uiString(R.string.work_empty_folder),when {
                                selecting->uiString(R.string.work_go_up_to_select_another_file)
                                canCreate->uiString(R.string.work_tap_to_create_a_file_or)
                                else->uiString(R.string.work_this_location_is_read_only)
                            })
                        }
                        itemsIndexed(filtered,key={_,it->it.path}){index,entry->
                            val label=if(entry.directory)uiString(R.string.work_open_folder) else uiString(R.string.work_open_editor)
                            val readable=entry.available
                            val editable=!locked && readable && !atHome
                            val managed=entry.path.startsWith("tree-") && atHome
                            fun visitEntry(){
                                if(!readable){
                                    if(atHome && !locked && (managed || entry.detail=="需要授权"))addRoot(entry.path)
                                    else task=BrowserTask(BrowserAction.Info,path,entry)
                                    return
                                }
                                if(entry.directory){known[entry.path]=entry.writable;visit(entry.path)}
                                else if(selection!=null)selection.toggle(entry.path) else open(entry.path)
                            }
                            val summary=remember(entry){listOfNotNull(
                                workDeviceDetail(entry.detail).takeIf {it.isNotBlank()},
                                if(!entry.directory && entry.size>=0)Formatter.formatFileSize(ws.context,entry.size) else null,
                                deviceDate(entry.modified).takeIf {it.isNotEmpty()},
                                when {
                                    !readable && entry.detail.isNotBlank()->null
                                    !readable->uiString(R.string.work_unavailable)
                                    !entry.writable->uiString(R.string.work_read_only_badge)
                                    else->null
                                }
                            ).joinToString(" · ")}
                            val icon=when {
                                !readable->"warning"
                                managed->"clip"
                                atHome->"device"
                                entry.directory->"files"
                                else->"file"
                            }
                            DeviceRow(icon,entry.displayName(),summary,compact,Modifier.animateItem().workspaceArrival(index+1),
                                selected=!selecting && entry.path==current,enabled=!selecting || readable,
                                checked=if(readable && !entry.directory)selection?.contains(entry.path) else null,
                                choices=if(selecting)null else ({
                                    buildList {
                                        add(WorkbenchChoice(label,readable){visitEntry()})
                                        add(WorkbenchChoice(uiString(R.string.work_details)){task=BrowserTask(BrowserAction.Info,path,entry)})
                                        add(WorkbenchChoice(uiString(R.string.work_copy_workspace_path)){copyWorkspaceText(ws.context,uiString(R.string.work_workspace_path),entry.path)})
                                        if(!atHome && entry.directory)add(WorkbenchChoice(
                                            if(entry.path in favorites)uiString(R.string.work_remove_favorite) else uiString(R.string.work_favorite_folder),readable){pin(entry.path)})
                                        if(managed)add(WorkbenchChoice(uiString(R.string.work_revoke_access),!locked){task=BrowserTask(BrowserAction.Forget,path,entry)})
                                        if(!atHome && !entry.directory){
                                            add(WorkbenchChoice(uiString(R.string.work_copy_to),editable){chooseSource(entry,BrowserAction.Copy)})
                                            add(WorkbenchChoice(uiString(R.string.work_move_to),editable && entry.deletable){chooseSource(entry,BrowserAction.Move)})
                                            add(WorkbenchChoice(uiString(R.string.work_rename),editable && entry.deletable && canCreate){task=BrowserTask(BrowserAction.Rename,path,entry)})
                                        }
                                        if(!atHome)add(WorkbenchChoice(if(entry.directory)uiString(R.string.work_delete_empty_folder) else uiString(R.string.work_delete),editable && entry.deletable){
                                            task=BrowserTask(BrowserAction.Delete,path,entry)
                                        })
                                    }
                                })){visitEntry()}
                        }
                        if(atHome && query.isBlank()){
                            if(access!=DeviceMode.STANDARD)item(key="privileged"){
                                DeviceRow("files",access.title+uiString(R.string.work_browse_root),uiString(R.string.work_read_only_system_access),compact,
                                    Modifier.workspaceArrival(filtered.size+1),enabled=!locked){showRoot=true}
                            }
                            if(!selecting || roots.none {it.available})item(key="grant"){
                                DeviceRow("plus",uiString(R.string.work_grant_folder_access),if(selecting)uiString(R.string.work_add_a_location_with_the_file)
                                    else uiString(R.string.work_add_location_via_picker),compact,
                                    Modifier.workspaceArrival(filtered.size+2),enabled=!locked){addRoot()}
                            }
                            if(favorites.isNotEmpty()){
                                item {DeviceSection(uiString(R.string.work_favorites))}
                                items(favorites,key={"pin-"+it}){favorite->
                                    DeviceRow("files",favorite.substringAfterLast('/'),uiString(R.string.work_favorite)+favorite.deviceParent().deviceLabel(labels),
                                        compact,choices=if(selecting)null else ({listOf(WorkbenchChoice(uiString(R.string.work_remove_favorite)){pin(favorite)})})){visit(favorite)}
                                }
                            }
                            if(data.recent.isNotEmpty()){
                                item {DeviceSection(uiString(R.string.work_recently_edited),uiString(R.string.work_global))}
                                items(data.recent,key={"recent-"+it.id}){record->
                                    DeviceRow("file",record.path.substringAfterLast('/'),deviceDate(record.time)+" · "+record.path.deviceParent().deviceLabel(labels),
                                        compact,selected=record.path==current,checked=selection?.contains(record.path)){
                                        if(selection!=null)selection.toggle(record.path) else open(record.path)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    DialogRequest(task){request->
        key(request){BrowserDialog(request,journal,labels,locked,close={task=null}){target->
            task=null
            if(request.action==BrowserAction.Copy || request.action==BrowserAction.Move || request.action==BrowserAction.Forget)
                clipboard=null
            if(request.action==BrowserAction.Forget || request.action==BrowserAction.Delete && request.entry?.directory==true)
                pins=favorites.filterNot {it==target || it.startsWith(target+"/")}.joinToString("\n")
            refresh++;changed()
            if(request.action==BrowserAction.Create)open(target)
        }}
    }
}
