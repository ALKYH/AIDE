package com.alky.aide

import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent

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
    revision:Int,overlayOpen:Boolean,goTo:(String)->Unit,open:(String)->Unit,create:()->Unit,changed:(String?,String?)->Unit,editor:()->Unit){
    var request by remember(ws){mutableStateOf<FileRequest?>(null)}
    val deviceMode by pref(ws.context.getSharedPreferences("studio",0),"deviceMode",DeviceMode.STANDARD.name)
    var showRoot by remember {mutableStateOf(false)}
    if(showRoot && deviceMode==DeviceMode.ROOT.name)RootBrowser {showRoot=false}
    var addMenu by remember {mutableStateOf(false)}
    var searching by rememberSaveable {mutableStateOf(false)}
    var query by rememberSaveable {mutableStateOf("")}
    var refresh by remember {mutableIntStateOf(0)}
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
        when {
            searching->{searching=false;query=""}
            directory.isNotEmpty()->goTo(directory.substringBeforeLast('/',""))
            else->editor()
        }
    }
    val backProgress=rememberBackPreview(!overlayOpen){back()}
    Column(Modifier.fillMaxSize().backPreview(backProgress)){
        GroupCard {
            Box(incomingPanelAction()){WorkspacePanelHeader("项目文件",directory.ifEmpty {"项目根目录"}){
                if(directory.isNotEmpty())ActionIcon("up","上一级目录"){goTo(directory.substringBeforeLast('/',""))}
                ActionIcon("search","筛选当前目录"){searching=!searching;query=""}
                Box{
                    ActionIcon("plus","新建条目",entries!=null){addMenu=true}
                    WorkbenchMenu(addMenu,{addMenu=false},listOf(WorkbenchChoice("新建文件"){create()},
                        WorkbenchChoice("新建文件夹"){request=FileRequest(FileAction.MKDIR,directory,true)})+
                        if(deviceMode==DeviceMode.ROOT.name)listOf(WorkbenchChoice("浏览根目录"){showRoot=true}) else emptyList(),alignEnd=true)
                }
            }
            }
            PanelExpansion(searching){
                AideInput(query,{query=it},Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),hint="筛选当前目录",clearable=true)
            }
        }
        val visible=remember(entries,query){entries.orEmpty().filter {it.path.substringAfterLast('/').contains(query,true)}}
        key(directory){
            LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=LocalDockInset.current+64.dp)){
                when {
                    error!=null->item {SettingsAction("重新读取目录",error){refresh++}}
                    entries==null->item {Text("正在读取目录…",Modifier.padding(16.dp))}
                    visible.isEmpty()->item {BasicComponent(title=if(query.isBlank())"目录为空" else "没有匹配的文件")}
                    else->items(visible,key={it.path}){entry->
                        val name=entry.path.substringAfterLast('/')
                        var menu by remember(entry.path){mutableStateOf(false)}
                        fun ask(action:FileAction){request=FileRequest(action,entry.path,entry.directory)}
                        fun visit(){query="";searching=false;if(entry.directory)goTo(entry.path) else open(entry.path)}
                        BasicComponent(insideMargin=PaddingValues(start=12.dp,end=4.dp),modifier=Modifier.combinedClickable(onLongClickLabel="条目操作",
                            onLongClick={menu=true},onClick={if(entry.directory)visit() else ask(FileAction.INFO)}),
                            endActions={
                                if(entry.path==current)Box(incomingPanelAction().heightIn(min=48.dp),contentAlignment=Alignment.Center){Glyph("check",16,tint=MaterialTheme.colorScheme.primary)}
                                Box(incomingPanelAction()){
                                    ActionIcon("more","条目操作 "+name){menu=true}
                                    WorkbenchMenu(menu,{menu=false},buildList {
                                        add(WorkbenchChoice(if(entry.directory)"打开文件夹" else "打开编辑器"){visit()})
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
    DialogRequest(request){entry->
        key(entry){WorkspaceFileDialog(ws,entry,{request=null},open={if(entry.directory)goTo(it) else open(it)},changed=changed)}
    }

}
