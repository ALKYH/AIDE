package com.alky.aide

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
 import androidx.compose.ui.draw.drawWithCache
 import androidx.compose.ui.graphics.Brush
 import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun GitChangesPreview(changes:List<GitChange>?,error:String?,open:(GitChange)->Unit){
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=WorkbenchGutter,vertical=6.dp)){
        when {
            error!=null -> item {WorkspaceEmpty("warning","读取变更失败",error)}
            changes==null -> item {DeviceNotice("正在读取变更…")}
            changes.isEmpty() -> item {WorkspaceEmpty("check","工作区干净","没有待提交的变更")}
            else -> items(changes,key={it.path}){change->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).clickable {open(change)}
                    .heightIn(min=60.dp).padding(start=12.dp,end=4.dp,top=6.dp,bottom=6.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    MovingChangeLabel(change,null,Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable internal fun WorkspaceBreadcrumbs(path:String,roots:Map<String,String>,go:(String)->Unit,
    modifier:Modifier,homeTitle:String="设备"){
    val scroll=rememberScrollState()
    LaunchedEffect(path,scroll.maxValue){scroll.scrollTo(scroll.maxValue)}
    val segments=remember(path){
        if(path.isEmpty())emptyList() else {
            var end=-1
            path.split('/').map {part->
                end+=part.length+1
                path.substring(0,end) to part
            }
        }
    }
    val colors=MaterialTheme.colorScheme
    val paper=workspacePaper()
    BoxWithConstraints(modifier){
        val labelWidth=minOf(178.dp,(maxWidth-18.dp).coerceAtLeast(32.dp))
        Row(Modifier.fillMaxWidth().drawWithCache {
            val edge=minOf(size.width/4,16.dp.toPx())
            val left=Brush.horizontalGradient(listOf(paper,paper.copy(alpha=0f)),endX=edge)
            val right=Brush.horizontalGradient(listOf(paper.copy(alpha=0f),paper),startX=size.width-edge)
            onDrawWithContent {
                drawContent()
                val ltr=layoutDirection==LayoutDirection.Ltr
                if(if(ltr)scroll.canScrollBackward else scroll.canScrollForward)drawRect(left)
                if(if(ltr)scroll.canScrollForward else scroll.canScrollBackward)drawRect(right)
            }
        }.horizontalScroll(scroll),verticalAlignment=Alignment.CenterVertically){
            for(index in -1..segments.lastIndex){
                val target=if(index<0)"" else segments[index].first
                if(index>=0)Glyph("right",14,tint=colors.onSurfaceVariant)
                val current=target==path
                val label=when(index){
                    -1->homeTitle
                    0->roots[target] ?: target
                    else->segments[index].second
                }
                val action=if(current)Modifier.semantics {heading()} else Modifier.clickable {go(target)}
                Box(Modifier.clip(RoundedCornerShape(12.dp)).then(action)
                    .heightIn(min=48.dp).padding(horizontal=7.dp),contentAlignment=Alignment.Center){
                    Text(label,Modifier.widthIn(max=labelWidth),style=if(path.isEmpty())workspaceTitle() else workspaceBody(),
                        fontWeight=if(current)FontWeight.SemiBold else FontWeight.Medium,maxLines=1,
                        color=if(current)colors.onSurface else colors.primary,overflow=TextOverflow.MiddleEllipsis)
                }
            }
        }
    }
}

@Composable internal fun WorkspaceFilesPage(ws:Workspace,current:String,directory:String,
    revision:Int,overlayOpen:Boolean,goTo:(String)->Unit,open:(String,String)->Unit,create:()->Unit,changed:(String?,String?)->Unit,editor:()->Unit,
    selection:WorkspaceSelection?=null,tree:ProjectTreeState=remember(ws){ProjectTreeState()}){
    val selecting=selection!=null
    val touch=LocalTouch.current
    var request by remember(ws,selecting){mutableStateOf<FileRequest?>(null)}
    val access=if(selecting)DeviceMode.STANDARD else rememberDirectoryMode()
    var showRoot by remember(selecting){mutableStateOf(false)}
    if(showRoot && access!=DeviceMode.STANDARD)RootBrowser(access){showRoot=false}
    var addMenu by remember(selecting){mutableStateOf(false)}
    var searching by rememberSaveable(selecting){mutableStateOf(false)}
    var query by rememberSaveable(selecting){mutableStateOf("")}
    val switch=LocalWorkspaceMotion.current
    LaunchedEffect(ws,overlayOpen,revision,tree.refresh,selecting){
        if(!selecting && !overlayOpen){
            switch?.awaitIdle()
            tree.loadGit(ws,revision,false)
        }
    }
    var opening by remember(ws,directory,revision,selecting){mutableStateOf<String?>(null)}
    fun visit(path:String,folder:Boolean){
        if(folder){
            opening=null
            query="";searching=false
            tree.reveal(path)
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
    Column(Modifier.fillMaxSize().backPreview(backProgress),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
        WorkspaceSurface(incomingPanelAction()){
            Row(Modifier.fillMaxWidth().padding(start=if(directory.isEmpty())7.dp else 2.dp,end=2.dp,top=2.dp,bottom=2.dp),
                verticalAlignment=Alignment.CenterVertically){
                if(directory.isNotEmpty())ActionIcon("up","上一级目录"){visit(directory.substringBeforeLast('/',""),true)}
                WorkspaceBreadcrumbs(directory,emptyMap(),{visit(it,true)},Modifier.weight(1f),homeTitle="项目文件")
                if(!selecting && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=380)ActionIcon("collapse","全部折叠",tree.expanded.isNotEmpty()){
                    opening=null;query="";searching=false
                    tree.collapse();goTo("")
                    touch?.play(TouchCue.Close)
                }
                ActionIcon(if(searching)"back" else "search","搜索项目文件"){opening=null;searching=!searching;query=""}
                if(!selecting)Box{
                    ActionIcon("plus","新建条目",tree.rows!=null){opening=null;addMenu=true}
                    WorkbenchMenu(addMenu,{addMenu=false},listOf(WorkbenchChoice("新建文件"){create()},
                        WorkbenchChoice("新建文件夹"){request=FileRequest(FileAction.MKDIR,directory,true)})+
                        (if(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<380)listOf(WorkbenchChoice("全部折叠",tree.expanded.isNotEmpty()){
                            tree.collapse();goTo("");touch?.play(TouchCue.Close)
                        }) else emptyList())+
                        if(access!=DeviceMode.STANDARD)listOf(WorkbenchChoice(access.title+" · 浏览根目录"){showRoot=true}) else emptyList(),alignEnd=true)
                }
                ActionIcon("refresh","刷新目录"){opening=null;tree.changed(null,null)}
            }
            PanelExpansion(searching){
                val focus=remember {FocusRequester()}
                AideInput(query,{opening=null;query=it},Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=5.dp)
                    .focusRequester(focus),hint="搜索项目文件",icon="search",clearable=true)
                LaunchedEffect(Unit){focus.requestFocus()}
            }
        }
        ProjectTreeList(ws,tree,current,directory,revision,!overlayOpen,false,query,browse={folder->
            opening=null
            goTo(folder)
        },open={visit(it,false)},selection=selection,request={opening=null;request=it})
    }
    if(!selecting)DialogRequest(request){entry->
        key(entry){WorkspaceFileDialog(ws,entry,{request=null},open={visit(it,entry.directory)},changed={old,next->
            tree.changed(old,next)
            if(old!=null && (directory==old || directory.startsWith("$old/"))){
                goTo(if(next!=null)next+directory.removePrefix(old) else old.substringBeforeLast('/',""))
            }
            changed(old,next)
        })}
    }
}
