package com.alky.aide

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

private data class GitPrompt(val action:String,val target:String="",val label:String=target)
private val gitPages=linkedMapOf("提交图" to "history","变更" to "file","分支" to "graph","远程" to "cloud","储藏" to "save")

@Composable fun GitGraph(ws:Workspace,author:String,email:String,preview:Boolean,consumePreview:()->Unit,openDiff:(WorkspaceDiffRequest)->Unit,changed:()->Unit) {
    val git=remember(ws){ProjectGit(ws)}
    var page by pref(ws.preferences,"gitPanelPage","提交图")
    var expanded by rememberSaveable {mutableStateOf(false)}
    var compact by pref(ws.preferences,"gitGraphCompact","关")
    var view by remember(ws){mutableStateOf<GitView?>(null)}
    var status by remember {mutableStateOf("")}
    var failed by remember {mutableStateOf(false)}
    var running by remember {mutableStateOf(false)}
    var prompt by remember {mutableStateOf<GitPrompt?>(null)}
    var detail by remember(ws){mutableStateOf<GitNode?>(null)}
    var limit by rememberSaveable {mutableIntStateOf(100)}
    val scope=rememberCoroutineScope()
    fun execute(result:String,operation:()->Unit){
        if(running)return
        running=true;status="";failed=false
        scope.launch {
            try {withContext(Dispatchers.IO){operation()};status=result}
            catch(e:CancellationException){throw e}
            catch(e:Exception){failed=true;status=e.localizedMessage ?: "Git 操作失败"}
            finally {
                try {view=withContext(Dispatchers.IO){git.view(limit)};changed()}
                catch(e:CancellationException){throw e}
                catch(e:Exception){failed=true;status=e.localizedMessage.orEmpty()}
                finally{running=false}
            }
        }
    }
    val motion=LocalWorkspaceListMotion.current
    var refresh by remember {mutableIntStateOf(0)}
    LaunchedEffect(preview){
        if(preview){
            page="变更";expanded=false
            consumePreview()
            refresh++
        }
    }
    LaunchedEffect(ws,limit,refresh,motion?.active){
        if(preview || (motion?.active==true && motion.seed!=null))return@LaunchedEffect
        try {view=withContext(Dispatchers.IO){git.view(limit)}}
        catch(e:CancellationException){throw e}
        catch(e:Exception){failed=true;status=e.localizedMessage.orEmpty()}
    }
    LaunchedEffect(view,motion?.active){if(view!=null && motion?.active==false)motion.seed=null}
    val selectedPage=if(preview || motion?.active==true)"变更" else page
    val seeded=remember(motion?.seed){motion?.seed?.let {
        GitView(it.branch,emptyList(),it.changes,emptyList(),emptyList(),emptyList(),emptyList(),null,null)
    }}
    val data=if(selectedPage=="变更")view.takeUnless {motion?.active==true} ?: seeded ?: view else view
    GroupCard {
        Row(Modifier.fillMaxWidth().then(incomingPanelAction()),verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.weight(1f).clickable {expanded=!expanded}.heightIn(min=52.dp).padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Glyph(gitPages.getValue(selectedPage),19,tint=MaterialTheme.colorScheme.primary)
                Text(selectedPage,style=MaterialTheme.typography.titleMedium)
                Text(data?.branch.orEmpty(),Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelMedium)
                Glyph(if(expanded)"up" else "down",16)
            }
            ActionIcon("redo","刷新 Git",!running){execute("已刷新"){}}
        }
        PanelExpansion(expanded){
            OptionRail(gitPages.map {(name,icon)->RailOption(name,icon)},page,Modifier.padding(start=6.dp,end=6.dp,bottom=6.dp)){
                page=it;status=""
            }
        }
    }
    if(running || (data==null && !failed))LinearProgressIndicator(Modifier.fillMaxWidth())
    if(status.isNotBlank())Text(status.take(500),Modifier.padding(vertical=4.dp),style=MaterialTheme.typography.bodySmall,
        color=if(failed)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    if(data!=null)PanelSwap(selectedPage,Modifier.fillMaxSize(),immediate=preview || motion?.active==true,direction={from,to->gitPages.keys.indexOf(to).compareTo(gitPages.keys.indexOf(from))}){shownPage->
        val graphScroll=rememberScrollState()
        val lanes=remember(data.commits){data.commits.maxOfOrNull {maxOf(it.before.size,it.after.size)} ?: 1}
        val staged=data.changes.filter {it.index!=null}
        val unstaged=data.changes.filter {it.worktree!=null}
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=LocalDockInset.current+64.dp)){
            when(shownPage){
                "提交图"->{
                    item {GitSection("提交记录",if(compact=="开")"标准视图" else "紧凑视图"){compact=if(compact=="开")"关" else "开"}}
                    if(data.commits.isEmpty())item {GitEmpty("尚无提交","前往变更，暂存文件后即可创建第一次提交。"){page="变更"}}
                    items(data.commits,key={it.id}){node->CommitRow(node,compact=="开",lanes,graphScroll,!running,
                        click={detail=node},select={action->
                            when(action){
                                "查看提交详情"->detail=node
                                "复制提交 SHA"->copyWorkspaceText(ws.context,"提交 SHA",node.id)
                                else->prompt=GitPrompt(action,node.id,node.title)
                            }
                        })}
                    if(data.commits.size==limit)item {WorkbenchButton({limit+=100},enabled=!running){Text("加载更多提交")}}
                }
                "变更"->{
                    item {GitSection("暂存区 · "+staged.size,"提交",staged.isNotEmpty() && !running){prompt=GitPrompt("提交暂存内容")}}
                    items(staged,key={"i/"+it.path}){change->ChangeRow(change,true,!running,
                        {openDiff(change.diffRequest("暂存区"))},{execute("已取消暂存"){git.stage(change.path,false,change.indexFrom)}})}
                    item {GitSection("工作区 · "+unstaged.size,"全部暂存",unstaged.isNotEmpty() && !running){
                        execute("已暂存工作区变更"){git.useRepo {g->g.add().addFilepattern(".").call();g.add().setUpdate(true).addFilepattern(".").call()}}
                    }}
                    items(unstaged,key={"w/"+it.path}){change->ChangeRow(change,false,!running,
                        {openDiff(change.diffRequest("工作区"))},{execute("已暂存"){git.stage(change.path,true,change.worktreeFrom)}})}
                    if(data.changes.isEmpty())item {GitEmpty("工作区干净","所有变更都已提交。")}
                }
                "分支"->{
                    item {GitSection("本地分支 · "+data.branches.size,"新建分支",!running && data.commits.isNotEmpty()){prompt=GitPrompt("新建分支")}}
                    if(data.branches.isEmpty())item {GitEmpty("当前分支 "+data.branch,"首次提交后可创建和切换分支。")}
                    items(data.branches,key={it}){branch->GitActionsRow("graph",branch,if(branch==data.branch)"当前分支" else "本地分支",
                        if(branch==data.branch)listOf("重命名分支") else listOf("切换分支","合并到当前分支","重命名分支","删除分支"),!running){prompt=GitPrompt(it,branch)}}
                    if(data.trackingBranches.isNotEmpty())item {Text("远程跟踪分支",Modifier.padding(12.dp),style=MaterialTheme.typography.titleSmall)}
                    items(data.trackingBranches,key={"remote/"+it}){branch->GitActionsRow("graph",branch,"远程跟踪分支",listOf("检出远程分支"),!running){
                        prompt=GitPrompt(it,branch)
                    }}
                }
                "远程"->{
                    item {GitSection("远程仓库 · "+data.remotes.size,"添加远程",!running){prompt=GitPrompt("添加远程")}}
                    if(data.remotes.isEmpty())item {GitEmpty("尚未连接远程","添加 HTTPS 仓库地址即可获取、拉取和推送。")}
                    items(data.remotes,key={it.name}){remote->GitActionsRow("release",remote.name,remote.url,listOf("获取","拉取","推送","编辑远程","移除远程"),!running,primary="拉取"){
                        prompt=GitPrompt(it,remote.name,remote.url)
                    }}
                }
                "储藏"->{
                    item {GitSection("储藏 · "+data.stashes.size,"新建储藏",!running && data.changes.isNotEmpty() && data.commits.isNotEmpty()){prompt=GitPrompt("新建储藏")}}
                    if(data.stashes.isEmpty())item {GitEmpty("暂无储藏","可暂存当前修改和未跟踪文件，稍后再恢复。")}
                    itemsIndexed(data.stashes,key={i,stash->"$i/"+stash.id}){i,stash->GitActionsRow("save",stash.title,"stash@{"+i+"} · "+stash.id.take(7),
                        listOf("应用储藏","弹出储藏","删除储藏"),!running){prompt=GitPrompt(it,stash.id,stash.title)}}
                }
            }
        }
    }
    DialogRequest(prompt){p->key(p){
        val action=p.action
        var value by rememberSaveable {mutableStateOf(when(action){"重命名分支"->p.target;"检出远程分支"->p.target.substringAfter('/');"添加远程"->"origin";"编辑远程"->p.label;else->""})}
        var url by rememberSaveable {mutableStateOf("")}
        val field=when(action){"创建标签"->"标签名称";"从此创建分支","从此创建并切换分支","新建分支","重命名分支","检出远程分支"->"分支名称";"提交暂存内容"->"提交信息";"新建储藏"->"说明（可选）";"添加远程"->"远程名称";"编辑远程"->"HTTPS 仓库地址";else->null}
        val message=when(action){
            "提交暂存内容"->"将 "+data?.changes.orEmpty().count {it.index!=null}+" 个暂存文件提交到 "+data?.branch.orEmpty()
            "从此创建分支","从此创建并切换分支","创建标签"->p.label+"\n"+p.target.take(12)
            "新建分支"->"从 "+data?.branch.orEmpty()+" 创建并切换到新分支"
            "合并到当前分支"->p.target+" → "+data?.branch
            "推送","拉取"->p.target+" · "+(if(data?.trackingRemote==p.target)data?.trackingBranch else null).orEmpty().ifBlank {data?.branch.orEmpty()}
            "应用储藏"->p.label+"\n恢复变更并保留储藏。"
            "弹出储藏"->p.label+"\n恢复成功后移除此条储藏。"
            "删除储藏"->p.label+"\n删除后无法从储藏列表恢复。"
            "移除远程"->p.target+"\n解除本地远程关联。"
            "删除分支"->p.target+"\n仅可删除已合并的本地分支。"
            "新建储藏"->"包含已暂存、未暂存和未跟踪文件。"
            else->if(field==null)p.target else ""
        }
        WorkspaceDialog(onDismissRequest={prompt=null},title=action,text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(message.isNotEmpty())Text(message)
            if(field!=null)Field(value,{value=it},field)
            if(action=="添加远程")Field(url,{url=it},"HTTPS 仓库地址")
        }},confirmButton={WorkbenchButton({
            prompt=null
            execute(action+"完成"){
                when(action){
                    "从此创建分支","从此创建并切换分支","创建标签"->git.referenceAt(p.target,value.trim(),action)
                    "新建分支"->git.checkout(value.trim(),true)
                    "检出远程分支"->git.trackBranch(p.target,value.trim(),ws::invalidateBuild)
                    "切换分支"->git.checkout(p.target,false)
                    "重命名分支"->git.renameBranch(p.target,value.trim())
                    "删除分支"->git.removeBranch(p.target)
                    "合并到当前分支"->git.merge(p.target,author,email)
                    "提交暂存内容"->git.commit(value,author,email)
                    "添加远程"->git.saveRemote(value.trim(),url,false)
                    "编辑远程"->git.saveRemote(p.target,value,true)
                    "移除远程"->git.removeRemote(p.target)
                    "新建储藏"->git.saveStash(value,author,email,ws::invalidateBuild)
                    "应用储藏","弹出储藏","删除储藏"->git.restoreStash(p.target,action,ws::invalidateBuild)
                    else->git.sync(p.target,action,GitHubConnection(ws.context).read(),ws::invalidateBuild)
                }
            }
        },enabled=!running && (field==null || value.isNotBlank() || action=="新建储藏") && (action!="添加远程" || url.isNotBlank())){Text(when(action){"新建分支"->"创建并切换";"提交暂存内容"->"提交";else->"确认"})}},
            dismissButton={WorkbenchButton({prompt=null}){Text("取消")}})
    }}
    DialogRequest(detail){node->CommitDetails(git,node,openDiff){detail=null}}
}

@Composable private fun GitSection(title:String,action:String,enabled:Boolean=true,onAction:()->Unit){
    Row(Modifier.fillMaxWidth().then(incomingPanelAction()).padding(start=8.dp),verticalAlignment=Alignment.CenterVertically){
        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
        WorkbenchButton(onAction,enabled=enabled){Text(action)}
    }
}
@Composable private fun GitEmpty(title:String,note:String,open:(()->Unit)?=null){
    GroupCard {Column(Modifier.padding(16.dp)){
        Text(title,style=MaterialTheme.typography.titleSmall)
        Text(note,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(open!=null)WorkbenchButton(open){Text("查看变更")}
    }}
}
@Composable private fun ChangeRow(change:GitChange,staged:Boolean,enabled:Boolean,diff:()->Unit,toggle:()->Unit){
    Row(Modifier.fillMaxWidth().clickable(onClick=diff).heightIn(min=60.dp).padding(start=12.dp,end=4.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        MovingChangeLabel(change,if(staged)"暂存区" else "工作区",Modifier.weight(1f))
        Box(incomingPanelAction()){ActionIcon(if(staged)"undo" else "plus",(if(staged)"取消暂存 " else "暂存 ")+change.path,enabled,toggle)}
    }
}
@Composable private fun GitActionsRow(icon:String,title:String,subtitle:String,actions:List<String>,enabled:Boolean,primary:String?=null,select:(String)->Unit){
    var open by remember {mutableStateOf(false)}
    ListItem(headlineContent={Text(title)},supportingContent={Text(subtitle,maxLines=2,overflow=TextOverflow.Ellipsis)},
        leadingContent={Glyph(icon,tint=MaterialTheme.colorScheme.primary)},trailingContent={Row(verticalAlignment=Alignment.CenterVertically){
            if(primary!=null)ActionIcon("down","$primary $title",enabled){select(primary)}
            Box{
                ActionIcon("more",title+" 操作",enabled){open=true}
                WorkbenchMenu(open,{open=false},actions.map { a->WorkbenchChoice(a){select(a)} },alignEnd=true)
            }
        }},modifier=Modifier.clickable(enabled){open=true})
}

@Composable private fun CommitRow(node:GitNode,compact:Boolean,lanes:Int,scroll:ScrollState,enabled:Boolean,click:()->Unit,select:(String)->Unit){
    val scheme=MaterialTheme.colorScheme
    val colors=listOf(scheme.primary,scheme.tertiary,scheme.secondary,scheme.onSurfaceVariant)
    var menu by remember(node.id){mutableStateOf(false)}
    val lane=node.before.indexOf(node.id)
    Row(Modifier.fillMaxWidth().combinedClickable(onLongClickLabel="提交操作",onLongClick={menu=true},onClick=click).height(if(compact)48.dp else 68.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.width((16+lanes.coerceAtMost(6)*12).dp).horizontalScroll(scroll)){
        Canvas(Modifier.width((16+lanes*12).dp).fillMaxHeight()){
            fun x(i:Int)=(12+i*12).dp.toPx()
            val mid=size.height/2
            fun edge(i:Int,j:Int,from:Float,to:Float){
                val c=(from+to)/2
                val path=Path().apply {moveTo(x(i),from);cubicTo(x(i),c,x(j),c,x(j),to)}
                drawPath(path,colors[j%colors.size],style=Stroke(2.dp.toPx()))
            }
            node.before.forEachIndexed {i,id->
                val j=node.after.indexOf(id)
                if(id==node.id){if(node.hasChild)edge(i,i,0f,mid)} else if(j>=0)edge(i,j,0f,size.height)
            }
            node.parents.forEach {p->val j=node.after.indexOf(p);if(j>=0)edge(lane,j,mid,size.height)}
            drawCircle(colors[lane%colors.size],5.dp.toPx(),Offset(x(lane),mid))
            if(node.parents.size>1)drawCircle(scheme.surface,2.5.dp.toPx(),Offset(x(lane),mid))
        }
        }
        Column(Modifier.weight(1f).padding(horizontal=6.dp),verticalArrangement=Arrangement.Center){
            Text(node.title,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleSmall)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                if(node.refs.isNotEmpty())Surface(shape=CircleShape,color=scheme.secondaryContainer,modifier=Modifier.widthIn(max=110.dp)){
                    Text(node.refs.joinToString(", "),Modifier.padding(horizontal=7.dp),maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelSmall)
                }
                Text(node.id.take(7),fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.labelSmall,color=scheme.primary)
                if(!compact)Text(node.author+" · "+java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date(node.time)),maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelSmall)
            }
        }
        Box{
            ActionIcon("more","提交操作 "+node.id.take(7)){menu=true}
            WorkbenchMenu(menu,{menu=false},listOf("查看提交详情","复制提交 SHA","从此创建分支","从此创建并切换分支","创建标签").map {
                WorkbenchChoice(it,enabled=enabled || it=="查看提交详情" || it=="复制提交 SHA"){select(it)}
            },alignEnd=true)
        }
    }
}