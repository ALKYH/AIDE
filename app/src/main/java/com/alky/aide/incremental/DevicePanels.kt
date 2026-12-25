package com.alky.aide

import android.app.Activity
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    return (roots[root] ?: when(root){"home"->"工作目录";"primary"->"内部存储";else->root})+removePrefix(root)
}

@Composable internal fun DeviceSection(title:String,detail:String=""){
    val colors=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start=13.dp,end=12.dp,top=12.dp,bottom=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
        Text(title,Modifier.weight(1f),fontSize=13.sp,fontWeight=FontWeight.SemiBold,color=colors.primary,
            maxLines=1,overflow=TextOverflow.Ellipsis)
        if(detail.isNotEmpty())Text(detail,fontSize=12.sp,color=colors.onSurfaceVariant,maxLines=1)
    }
}

/** Shared touch targets for the compact sheet and the full file and history pages. */
@Composable internal fun DeviceRow(icon:String,title:String,summary:String,compact:Boolean,modifier:Modifier=Modifier,
    selected:Boolean=false,mark:String="",tint:Color=MaterialTheme.colorScheme.primary,
    choices:(()->List<WorkbenchChoice>)?=null,checked:Boolean?=null,enabled:Boolean=true,click:()->Unit){
    var menu by remember(choices!=null) {mutableStateOf(false)}
    val touch=LocalTouch.current
    val palette=MaterialTheme.colorScheme
    var menuUsed by remember {mutableStateOf(false)}
    fun expand(){menuUsed=true;menu=true;touch?.play(TouchCue.Open)}
    val highlighted=checked ?: selected
    val action=if(checked!=null)Modifier.toggleable(checked,enabled=enabled,role=Role.Checkbox,onValueChange={click()})
        else Modifier.combinedClickable(enabled=enabled,onLongClickLabel=if(choices!=null)"条目操作" else null,
            onLongClick=if(choices==null)null else { {expand()} },onClick=click)
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
        .background(if(highlighted)palette.primary.copy(.085f) else Color.Transparent)
        .then(action)
        .heightIn(min=if(compact)48.dp else 58.dp).padding(start=12.dp,end=2.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Box(Modifier.size(if(compact)29.dp else 34.dp).background(tint.copy(alpha=.09f),RoundedCornerShape(10.dp)),
            contentAlignment=Alignment.Center){
            if(mark.isNotEmpty())Text(mark,color=tint,fontSize=14.sp,fontWeight=FontWeight.Bold)
            else Glyph(icon,if(compact)17 else 19,tint=tint)
        }
        Column(Modifier.weight(1f).padding(vertical=5.dp)){
            Text(title,fontWeight=FontWeight.Medium,fontSize=if(compact)14.sp else 15.sp,maxLines=1,
                lineHeight=20.sp,color=if(highlighted)palette.primary else palette.onSurface,overflow=TextOverflow.Ellipsis)
            if(summary.isNotEmpty())Text(summary,fontSize=12.sp,lineHeight=17.sp,maxLines=1,
                color=palette.onSurfaceVariant,overflow=TextOverflow.Ellipsis)
        }
        if(checked==null && selected)Glyph("check",15,tint=palette.primary)
        if(checked!=null)Box(Modifier.width(44.dp),contentAlignment=Alignment.Center){
            Checkbox(state=ToggleableState(checked),onClick=null,enabled=enabled,modifier=Modifier.clearAndSetSemantics {})
        } else if(choices!=null)Box{
            ActionIcon("more","条目操作 "+title){expand()}
            if(menuUsed)WorkbenchMenu(menu,{menu=false},choices(),alignEnd=true)
        } else if(enabled)Box(Modifier.padding(end=15.dp)){Glyph("right",16,tint=palette.onSurfaceVariant)}
    }
}

@Composable private fun Breadcrumbs(path:String,roots:Map<String,String>,go:(String)->Unit,modifier:Modifier){
    val scroll=rememberScrollState()
    LaunchedEffect(path,scroll.maxValue){scroll.scrollTo(scroll.maxValue)}
    Row(modifier.horizontalScroll(scroll),verticalAlignment=Alignment.CenterVertically){
        val segments=remember(path){if(path.isEmpty())emptyList() else path.split('/')}
        val colors=MaterialTheme.colorScheme
        for(index in -1..segments.lastIndex){
            val target=if(index<0)"" else segments.take(index+1).joinToString("/")
            if(index>=0)Glyph("right",14,tint=colors.onSurfaceVariant)
            val selected=target==path
            val label=when(index){
                -1->"设备"
                0->roots[target] ?: target
                else->segments[index]
            }
            Box(Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled=!selected){go(target)}
                .heightIn(min=44.dp).padding(horizontal=7.dp),contentAlignment=Alignment.Center){
                Text(label,Modifier.widthIn(max=178.dp),fontSize=14.sp,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal,
                    maxLines=1,color=if(selected)colors.onSurface else colors.primary,overflow=TextOverflow.Ellipsis)
            }
        }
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
    val labels=remember(roots){roots.associate {it.path to it.name}}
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
            catch(e:Exception){error=e.localizedMessage ?: "无法访问该位置"}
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
        runCatching {grant.launch(request)}.onFailure {error="设备上没有可用的系统文件选择器"}
    }
    fun chooseSource(entry:DeviceEntry,action:BrowserAction)=runOperation {
        val bytes=withContext(Dispatchers.IO){checkNotNull(files.read(entry.path)){"文件已移动或删除"}}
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
        catch(e:Exception){error=e.localizedMessage ?: "暂时无法获取存储位置"}
    }
    Column(modifier.fillMaxSize().backPreview(back)){
        val header:@Composable ()->Unit={
            Row(Modifier.fillMaxWidth().padding(start=if(home)10.dp else 0.dp,end=2.dp),verticalAlignment=Alignment.CenterVertically){
                if(!home)ActionIcon("up","上一级目录"){visit(directory.deviceParent())}
                Breadcrumbs(directory,labels,::visit,Modifier.weight(1f))
                ActionIcon("search","筛选当前目录"){searching=!searching;query=""}
                if(!selecting)Box{
                    ActionIcon("plus","新建或添加位置",!locked){menu=true}
                    WorkbenchMenu(menu,{menu=false},buildList {
                        if(!home){
                            add(WorkbenchChoice("新建文件",canCreate){task=BrowserTask(BrowserAction.Create,directory)})
                            add(WorkbenchChoice("新建文件夹",canCreate){task=BrowserTask(BrowserAction.Mkdir,directory)})
                        }
                        add(WorkbenchChoice("授权文件夹"){addRoot()})
                        if(access!=DeviceMode.STANDARD)add(WorkbenchChoice(access.title+" · 浏览根目录"){showRoot=true})
                    },alignEnd=true)
                }
                ActionIcon("refresh","刷新目录"){refresh++;error=""}
            }
            PanelExpansion(searching){
                AideInput(query,{query=it},Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=5.dp),
                    hint="筛选当前目录",clearable=true)
            }
        }
        if(compact)header() else GroupCard {header()}
        PanelExpansion(!selecting && clipboard!=null){
            clipboard?.let {clip->
                Row(Modifier.fillMaxWidth().padding(start=12.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(clip.entry.name,Modifier.weight(1f),fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    WorkbenchButton({task=BrowserTask(clip.action,directory,clip.entry,clip.bytes)},enabled=canCreate && !locked){
                        Text(if(clip.action==BrowserAction.Copy)"复制到这里" else "移动到这里")
                    }
                    ActionIcon("close","取消文件操作"){clipboard=null}
                }
            }
        }
        if(error.isNotEmpty())SettingsAction("操作未完成",error){refresh++;error=""}
        if(waiting)Text("正在读取…",Modifier.padding(12.dp),style=MaterialTheme.typography.bodySmall)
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
                catch(e:Exception){Listing(emptyList(),emptyList(),e.localizedMessage ?: "暂时无法访问此目录")}
            }
            val data=page
            if(data==null)Text("正在读取目录…",Modifier.padding(16.dp),style=MaterialTheme.typography.bodySmall)
            else {
                val initial=remember {remembered[path]}
                val list=rememberLazyListState(initial?.first ?: 0, initial?.second ?: 0)
                DisposableEffect(path){onDispose {
                    if(remembered.size>=48)remembered.remove(remembered.keys.first())
                    remembered[path]=list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
                }}
                var sortMenu by remember {mutableStateOf(false)}
                val filtered=remember(query,data){if(query.isEmpty())data.rows else data.rows.filter {it.name.contains(query,true)}}
                LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(bottom=if(compact)6.dp else LocalDockInset.current+64.dp)){
                    if(data.error!=null)item {SettingsAction("重新读取目录",data.error){refresh++}}
                    else {
                        if(!atHome && !compact)item{
                            Row(Modifier.fillMaxWidth().padding(start=14.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically){
                                Text(filtered.size.toString()+" 项"+if(canCreate)"" else " · 只读",Modifier.weight(1f),
                                    color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=12.sp)
                                Box {
                                    WorkbenchButton({sortMenu=true}){
                                        Text(orderNames[order],fontSize=13.sp)
                                        Spacer(Modifier.width(5.dp));Glyph("down",14)
                                    }
                                    WorkbenchMenu(sortMenu,{sortMenu=false},orderNames.mapIndexed {index,name->
                                        WorkbenchChoice(name,selected=index==order){order=index}
                                    },alignEnd=true)
                                }
                            }
                        }
                        if(filtered.isEmpty())item {
                            if(query.isNotBlank())SettingsInfo("没有匹配的条目","可尝试更短的名称","search")
                            else if(!atHome)SettingsInfo("目录为空",when {
                                selecting->"返回上一级选择其他文件"
                                canCreate->"点上方加号创建文件或文件夹"
                                else->"此位置为只读"
                            },"files")
                        }
                        itemsIndexed(filtered,key={_,it->it.path}){index,entry->
                            val label=if(entry.directory)"打开文件夹" else "打开编辑器"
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
                                entry.detail.takeIf {it.isNotBlank()},
                                if(!entry.directory && entry.size>=0)Formatter.formatFileSize(ws.context,entry.size) else null,
                                deviceDate(entry.modified).takeIf {it.isNotEmpty()},
                                when {
                                    !readable && entry.detail.isNotBlank()->null
                                    !readable->"不可用"
                                    !entry.writable->"只读"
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
                            DeviceRow(icon,entry.name,summary,compact,Modifier.animateItem().workspaceArrival(index+1),
                                selected=!selecting && entry.path==current,enabled=!selecting || readable,
                                checked=if(readable && !entry.directory)selection?.contains(entry.path) else null,
                                choices=if(selecting)null else ({
                                    buildList {
                                        add(WorkbenchChoice(label,readable){visitEntry()})
                                        add(WorkbenchChoice("详细信息"){task=BrowserTask(BrowserAction.Info,path,entry)})
                                        add(WorkbenchChoice("复制工作区路径"){copyWorkspaceText(ws.context,"工作区路径",entry.path)})
                                        if(!atHome && entry.directory)add(WorkbenchChoice(
                                            if(entry.path in favorites)"取消收藏" else "收藏文件夹",readable){pin(entry.path)})
                                        if(managed)add(WorkbenchChoice("移除授权",!locked){task=BrowserTask(BrowserAction.Forget,path,entry)})
                                        if(!atHome && !entry.directory){
                                            add(WorkbenchChoice("复制到…",editable){chooseSource(entry,BrowserAction.Copy)})
                                            add(WorkbenchChoice("移动到…",editable && entry.deletable){chooseSource(entry,BrowserAction.Move)})
                                            add(WorkbenchChoice("重命名",editable && entry.deletable && canCreate){task=BrowserTask(BrowserAction.Rename,path,entry)})
                                        }
                                        if(!atHome)add(WorkbenchChoice(if(entry.directory)"删除空目录" else "删除",editable && entry.deletable){
                                            task=BrowserTask(BrowserAction.Delete,path,entry)
                                        })
                                    }
                                })){visitEntry()}
                        }
                        if(atHome && query.isBlank()){
                            if(access!=DeviceMode.STANDARD)item(key="privileged"){Box(Modifier.workspaceArrival(filtered.size+1)){
                                SettingsLink("files",access.title+" · 浏览根目录","只读 · 系统授权范围",enabled=!locked){showRoot=true}
                            }}
                            if(!selecting || roots.none {it.available})item {
                                Box(Modifier.workspaceArrival(filtered.size+2)){
                                    SettingsLink("plus","授权文件夹",if(selecting)"通过系统选择器添加工作区位置，可在文件页移除"
                                        else "通过系统文件选择器添加位置",enabled=!locked){addRoot()}
                                }
                            }
                            if(favorites.isNotEmpty()){
                                item {DeviceSection("收藏位置")}
                                items(favorites,key={"pin-"+it}){favorite->
                                    DeviceRow("files",favorite.substringAfterLast('/'),"收藏 · "+favorite.deviceParent().deviceLabel(labels),
                                        compact,choices=if(selecting)null else ({listOf(WorkbenchChoice("取消收藏"){pin(favorite)})})){visit(favorite)}
                                }
                            }
                            if(data.recent.isNotEmpty()){
                                item {DeviceSection("最近修改","全局")}
                                items(data.recent,key={"recent-"+it.id}){record->
                                    DeviceRow("history",record.path.substringAfterLast('/'),deviceDate(record.time)+" · "+record.path.deviceParent().deviceLabel(labels),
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
