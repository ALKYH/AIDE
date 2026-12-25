package com.alky.aide

import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class FileEntry(val path:String,val directory:Boolean)
private val entryOrder=compareByDescending<FileEntry> {it.directory}.thenBy(String.CASE_INSENSITIVE_ORDER){it.path}.thenBy {it.path}

@Composable internal fun GitChangesPreview(changes:List<GitChange>?,error:String?,open:(GitChange)->Unit){
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(vertical=4.dp)){
        when {
            error!=null -> item {SettingsInfo("读取变更失败",error)}
            changes==null -> item {Text("正在读取变更…",Modifier.padding(16.dp))}
            changes.isEmpty() -> item {BasicComponent(title="工作区干净",summary="没有待提交的变更")}
            else -> items(changes,key={it.path}){change->
                Row(Modifier.fillMaxWidth().clickable {open(change)}.heightIn(min=60.dp).padding(horizontal=16.dp,vertical=6.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    MovingChangeLabel(change,null,Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable internal fun WorkspaceFilesPage(ws:Workspace,current:String,directory:String,
    revision:Int,overlayOpen:Boolean,goTo:(String)->Unit,open:(String,String)->Unit,create:()->Unit,changed:(String?,String?)->Unit,editor:()->Unit,
    selection:WorkspaceSelection?=null){
    val selecting=selection!=null
    var request by remember(ws,selecting){mutableStateOf<FileRequest?>(null)}
    val access=if(selecting)DeviceMode.STANDARD else rememberDirectoryMode()
    var showRoot by remember(selecting){mutableStateOf(false)}
    if(showRoot && access!=DeviceMode.STANDARD)RootBrowser(access){showRoot=false}
    var addMenu by remember(selecting){mutableStateOf(false)}
    var searching by rememberSaveable(selecting){mutableStateOf(false)}
    var query by rememberSaveable(selecting){mutableStateOf("")}
    var refresh by remember {mutableIntStateOf(0)}
    var opening by remember(ws,directory,revision,selecting){mutableStateOf<String?>(null)}
    fun visit(path:String,folder:Boolean){
        if(folder){
            opening=null
            query="";searching=false
            goTo(path)
        }else if(selection!=null)selection.toggle(path) else opening=path
    }
    // Decode once, off the UI thread. A second tap replaces the pending read.
    LaunchedEffect(ws,directory,revision,opening,overlayOpen,selecting){
        if(selecting)return@LaunchedEffect
        val path=opening ?: return@LaunchedEffect
        if(overlayOpen){opening=null;return@LaunchedEffect}
        val text=try {
            withContext(Dispatchers.IO){ws.readSource(path)}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            if(opening==path){
                opening=null
                val reason=when(e){
                    is java.nio.charset.CharacterCodingException->"文件不是有效的 UTF-8 文本，无法编辑"
                    is IllegalArgumentException->e.message ?: "仅支持 2 MB 以内的 UTF-8 文本"
                    else->"无法打开文件，请检查读取权限和文件位置"
                }
                request=FileRequest(FileAction.INFO,path,false,reason)
            }
            return@LaunchedEffect
        }
        if(opening==path){
            opening=null
            open(path,text)
        }
    }
    val motion=LocalWorkspaceListMotion.current
    var entries by remember(ws,directory,revision,refresh){
        val index=motion?.directoryIndex?.takeIf {motion.mode=="文件"}
        mutableStateOf(index?.childrenOf(directory)?.map {FileEntry(it,it in index.folders)}?.sortedWith(entryOrder))
    }
    var error by remember(ws,directory,revision,refresh){mutableStateOf<String?>(null)}
    LaunchedEffect(ws,directory,revision,refresh,motion?.mode){
        if(motion?.mode=="文件" && entries!=null)return@LaunchedEffect
        try {
            entries=withContext(Dispatchers.IO){
                val root=if(directory.isEmpty())ws.root else ws.file(directory)
                val children=root.listFiles() ?: throw java.io.IOException("目录已移动或无法读取")
                children.asSequence().filter {it.isWorkspaceEntry()}
                    .map {FileEntry(it.relativeTo(ws.root).invariantSeparatorsPath,it.isDirectory)}
                    .sortedWith(entryOrder).toList()
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage ?: "读取目录失败"}
    }
    fun back(){
        opening=null
        when {
            selection!=null->selection.cancel()
            searching->{searching=false;query=""}
            directory.isNotEmpty()->goTo(directory.substringBeforeLast('/',""))
            else->editor()
        }
    }
    val backProgress=rememberBackPreview(!overlayOpen){back()}
    Column(Modifier.fillMaxSize().backPreview(backProgress)){
        GroupCard {
            Box(incomingPanelAction()){WorkspacePanelHeader("项目文件",directory.ifEmpty {"项目根目录"}){
                if(directory.isNotEmpty())ActionIcon("up","上一级目录"){visit(directory.substringBeforeLast('/',""),true)}
                ActionIcon("search","筛选当前目录"){opening=null;searching=!searching;query=""}
                if(!selecting)Box{
                    ActionIcon("plus","新建条目",entries!=null){opening=null;addMenu=true}
                    WorkbenchMenu(addMenu,{addMenu=false},listOf(WorkbenchChoice("新建文件"){create()},
                        WorkbenchChoice("新建文件夹"){request=FileRequest(FileAction.MKDIR,directory,true)})+
                        if(access!=DeviceMode.STANDARD)listOf(WorkbenchChoice(access.title+" · 浏览根目录"){showRoot=true}) else emptyList(),alignEnd=true)
                }
            }
            }
            PanelExpansion(searching){
                AideInput(query,{opening=null;query=it},Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),hint="筛选当前目录",clearable=true)
            }
        }
        val visible=remember(entries,query){entries.orEmpty().filter {it.path.substringAfterLast('/').contains(query,true)}}
        key(directory){
            LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=LocalDockInset.current+64.dp)){
                when {
                    error!=null->item {SettingsAction("重新读取目录",error){refresh++}}
                    entries==null->item {Text("正在读取目录…",Modifier.padding(16.dp))}
                    visible.isEmpty()->item {BasicComponent(title=if(query.isBlank())"目录为空" else "没有匹配的文件")}
                    else->itemsIndexed(visible,key={_,it->it.path}){index,entry->
                        if(selection!=null){
                            SelectionEntry(entry,selection,Modifier.workspaceArrival(index+1)){visit(entry.path,entry.directory)}
                            return@itemsIndexed
                        }
                        val name=entry.path.substringAfterLast('/')
                        var menu by remember(entry.path){mutableStateOf(false)}
                        fun ask(action:FileAction){request=FileRequest(action,entry.path,entry.directory)}
                        fun showMenu(){opening=null;menu=true}
                        val label=if(entry.directory)"打开文件夹" else "打开编辑器"
                        BasicComponent(insideMargin=PaddingValues(start=12.dp,end=4.dp),modifier=Modifier.workspaceArrival(index+1).combinedClickable(onLongClickLabel="条目操作",
                            onLongClick=::showMenu,onClickLabel=label,onClick={visit(entry.path,entry.directory)}),
                            endActions={
                                if(entry.path==current)Box(incomingPanelAction().heightIn(min=48.dp),contentAlignment=Alignment.Center){Glyph("check",16,tint=MaterialTheme.colorScheme.primary)}
                                Box(incomingPanelAction()){
                                    ActionIcon("more","条目操作 "+name){showMenu()}
                                    WorkbenchMenu(menu,{menu=false},buildList {
                                        add(WorkbenchChoice(label){visit(entry.path,entry.directory)})
                                        add(WorkbenchChoice("详细信息"){ask(FileAction.INFO)})
                                        add(WorkbenchChoice("复制相对路径"){copyWorkspaceText(ws.context,"相对路径",entry.path)})
                                        add(WorkbenchChoice("重命名或移动"){ask(FileAction.MOVE)})
                                        if(entry.directory)add(WorkbenchChoice("新建文件夹"){ask(FileAction.MKDIR)})
                                        else add(WorkbenchChoice("复制文件"){ask(FileAction.COPY)})
                                        add(WorkbenchChoice("删除"){ask(FileAction.DELETE)})
                                    },alignEnd=true)
                                }
                            }){MovingFileLabel(entry.path,entry.directory,false)}
                    }
                }
            }
        }
    }
    if(!selecting)DialogRequest(request){entry->
        key(entry){WorkspaceFileDialog(ws,entry,{request=null},open={visit(it,entry.directory)},changed=changed)}
    }

}

@Composable private fun SelectionEntry(entry:FileEntry,selection:WorkspaceSelection,modifier:Modifier,visit:()->Unit){
    val checked=!entry.directory && selection.contains(entry.path)
    val interaction=if(entry.directory)modifier.clickable(onClickLabel="打开文件夹",onClick=visit)
        else modifier.toggleable(value=checked,role=Role.Checkbox){visit()}
    BasicComponent(insideMargin=PaddingValues(start=12.dp,end=16.dp),modifier=interaction,
        endActions={
            Box(Modifier.heightIn(min=48.dp).clearAndSetSemantics {},contentAlignment=Alignment.Center){
                if(entry.directory)Glyph("right",18,tint=MiuixTheme.colorScheme.onSurfaceVariantSummary)
                else Checkbox(state=if(checked)ToggleableState.On else ToggleableState.Off,onClick=null)
            }
        }){MovingFileLabel(entry.path,entry.directory,false)}
}
