package com.alky.aide

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.CompositingStrategy
import java.lang.ref.WeakReference
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.BasicComponent
import java.text.DateFormat
import java.util.Date

// The same file can also be present in the other section. Only lift the
// destination row, and share one clock for a bulk stage.
private class GitTransfer(val staged:Boolean,val paths:Set<String>){
    val lift=Animatable(1f)
}

private data class GitPrompt(val action:String,val target:String="",val label:String=target)
private val gitPages=linkedMapOf("提交图" to "history","变更" to "file","分支" to "graph","远程" to "cloud","储藏" to "save")

private val gitOptions=gitPages.map {(name,icon)->RailOption(name,icon)}

// Kept by the workspace across a trip to a diff. Persist only primitive scroll
// coordinates, not LazyListState (which holds measured rows) or the repository.
internal class GitPaneState {
    val positions=mutableMapOf<String,Pair<Int,Int>>()
    var horizontal=0
    var limit=100
    var expanded=false
    var returning:WeakReference<GitView>?=null
}

// A single render-layer entrance for the visible viewport. Avoid independent
// clocks on rows and avoid a full-screen offscreen alpha buffer.
@Composable internal fun Modifier.gitArrival(key:Any,enabled:Boolean=true,direction:Int=0):Modifier {
    var settled by remember(key){mutableStateOf(!enabled)}
    if(settled)return this
    val progress=remember(key){Animatable(0f)}
    LaunchedEffect(progress){
        progress.animateTo(1f,tween(205))
        settled=true
    }
    return graphicsLayer {
        compositingStrategy=CompositingStrategy.ModulateAlpha
        val left=1f-progress.value
        alpha=1f-.62f*left
        translationY=left*(if(direction==0)10.dp else 3.dp).toPx()
        translationX=left*direction*16.dp.toPx()
    }
}

@Composable internal fun GitLoading(loading:Boolean){
    // Most local reads complete before the first transition finishes.
    var show by remember {mutableStateOf(false)}
    LaunchedEffect(loading){
        if(loading)delay(125)
        show=loading
    }
    if(show && loading)top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable internal fun GitGraph(ws:Workspace,author:String,email:String,preview:Boolean,consumePreview:()->Unit,openDiff:(WorkspaceDiffRequest)->Unit,pane:GitPaneState=remember(ws){GitPaneState()},changed:()->Unit) {
    val git=remember(ws){ProjectGit(ws)}
    var page by pref(ws.preferences,"gitPanelPage","提交图")
    var expanded by rememberSaveable {mutableStateOf(pane.expanded)}
    var compact by pref(ws.preferences,"gitGraphCompact","关")
    var view by remember(ws){mutableStateOf(pane.returning?.get().takeUnless {preview})}
    var loading by remember(ws){mutableStateOf(true)}
    var status by remember {mutableStateOf("")}
    var failed by remember {mutableStateOf(false)}
    var modifying by remember {mutableStateOf(false)}
    val running=modifying || loading
    var stageMessage by remember {mutableStateOf("")}
    LaunchedEffect(stageMessage){
        if(stageMessage.isNotEmpty()){delay(1800);stageMessage=""}
    }
    var prompt by remember {mutableStateOf<GitPrompt?>(null)}
    var detail by remember(ws){mutableStateOf<GitNode?>(null)}
    var limit by rememberSaveable {mutableIntStateOf(pane.limit)}
    SideEffect {pane.limit=limit;pane.expanded=expanded}
    fun inspect(request:WorkspaceDiffRequest){
        pane.returning=view?.let { WeakReference(it) }
        openDiff(request)
    }
    val scope=rememberCoroutineScope()
    var transfer by remember(ws){mutableStateOf<GitTransfer?>(null)}
    LaunchedEffect(transfer){
        val flight=transfer ?: return@LaunchedEffect
        flight.lift.animateTo(0f,tween(durationMillis=180,delayMillis=190))
        if(transfer===flight)transfer=null
    }
    fun execute(result:String,anchor:LazyListState?=null,move:GitTransfer?=null,operation:()->Unit){
        if(modifying || loading)return
        modifying=true;status="";stageMessage="";failed=false
        scope.launch {
            try {withContext(Dispatchers.IO){operation()}}
            catch(e:CancellationException){throw e}
            catch(e:Exception){failed=true;status=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_git_operation_failed)}
            finally {
                try {
                    val refreshed=withContext(Dispatchers.IO){git.view(limit)}
                    // Don't let LazyColumn follow the first visible key all the way to
                    // the other section when staging that row far down a large list.
                    if(anchor!=null && !anchor.isScrollInProgress && anchor.firstVisibleItemIndex>0){
                        anchor.requestScrollToItem(anchor.firstVisibleItemIndex,anchor.firstVisibleItemScrollOffset)
                    }
                    transfer=move.takeUnless {failed}
                    view=refreshed
                    if(!failed){
                        if(anchor!=null)stageMessage=result else status=result
                    }
                    changed()
                }
                catch(e:CancellationException){throw e}
                catch(e:Exception){failed=true;status=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_read_git_status)}
                finally{modifying=false}
            }
        }
    }
    val motion=LocalWorkspaceListMotion.current
    LaunchedEffect(preview){
        if(preview){
            page="变更";expanded=false
            pane.positions.remove("变更")
            consumePreview()
        }
    }
    val handoff=preview || motion?.active==true
    val active=LocalPanelActive.current
    LaunchedEffect(ws,limit,handoff,active){
        if(handoff || !active)return@LaunchedEffect
        pane.returning=null
        loading=true
        val count=limit
        try {view=withContext(Dispatchers.IO){git.view(count)}}
        catch(e:CancellationException){throw e}
        catch(e:Exception){failed=true;status=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_read_git_status)}
        finally {loading=false}
    }
    LaunchedEffect(view,motion?.active){if(view!=null && motion?.active==false)motion.seed=null}
    val selectedPage=if(preview || motion?.active==true)"变更" else page.takeIf {it in gitPages} ?: "提交图"
    val seeded=remember(motion?.seed){motion?.seed?.let {
        GitView(it.branch,emptyList(),it.changes,emptyList(),emptyList(),emptyList(),emptyList(),null,null)
    }}
    val data=if(selectedPage=="变更")view.takeUnless {motion?.active==true} ?: seeded ?: view else view
    WorkspaceSurface(Modifier.fillMaxWidth().then(incomingPanelAction())) {
        val rotation=animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="Git 导航")
        Row(Modifier.fillMaxWidth().padding(end=4.dp),verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.weight(1f).clickable(onClickLabel=if(expanded)uiString(R.string.work_collapse_git_menu) else uiString(R.string.work_expand_git_menu)){
                expanded=!expanded
            }.semantics {stateDescription=if(expanded)uiString(R.string.work_expanded) else uiString(R.string.work_collapsed_state)}
                .heightIn(min=60.dp).padding(start=12.dp,end=4.dp,top=8.dp,bottom=8.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                ChatSwap(selectedPage,Modifier.weight(1f)){shown->
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        WorkspaceIcon(gitPages.getValue(shown))
                        Column(Modifier.weight(1f)){
                            Text(workLabel(shown),style=workspaceTitle(),maxLines=1,modifier=Modifier.semantics {heading()})
                            if(!data?.branch.isNullOrBlank())ChatSwap(stageMessage.takeIf {shown=="变更" && it.isNotBlank()} ?: data.branch){detailText->
                                Text(detailText,style=workspaceMeta(),maxLines=1,overflow=TextOverflow.MiddleEllipsis,
                                    color=if(detailText==data.branch)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                Box(Modifier.graphicsLayer {rotationZ=rotation.value}){
                    Glyph("down",17,tint=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ActionIcon("refresh",uiString(R.string.work_refresh_git),!running){execute(uiString(R.string.work_refreshed)){}}
        }
        PanelExpansion(expanded){
            BoxWithConstraints(Modifier.fillMaxWidth().padding(start=8.dp,end=8.dp,bottom=8.dp)){
                val short=maxWidth < (46*LocalDensity.current.fontScale*gitOptions.size).dp
                val choices=gitPages.map { (key,icon)->RailOption(workLabel(key),icon) }
                    OptionRail(choices,workLabel(selectedPage),iconOnly=short){label->
                        page=gitPages.keys.first {workLabel(it)==label}
                        status=""
                        stageMessage=""
                    }
            }
        }
        Box(Modifier.fillMaxWidth().height(3.dp)){
            GitLoading(!handoff && running)
        }
    }
    ChatSlot(status.takeIf {it.isNotBlank()}?.let {it to failed}){(message,error)->
        val ink=if(error)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        Row(Modifier.fillMaxWidth().background(ink.copy(alpha=.08f),workspaceShape())
            .padding(start=14.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(9.dp)){
            Glyph(if(error)"warning" else "check",16,tint=ink)
            SelectionContainer(Modifier.weight(1f).heightIn(max=110.dp).verticalScroll(rememberScrollState()).padding(vertical=8.dp)){
                Text(message.take(500),style=workspaceMeta(),color=ink)
            }
            ActionIcon("close",uiString(R.string.work_dismiss_tip)){status=""}
        }
    }
    if(data!=null)PanelSwap(selectedPage,Modifier.fillMaxSize().gitArrival(Unit,enabled=!handoff && !loading),
        immediate=handoff,fixedSize=true,direction={from,to->gitPages.keys.indexOf(to).compareTo(gitPages.keys.indexOf(from))}){shownPage->
        val position=pane.positions[shownPage].takeUnless {handoff}
        val list=rememberLazyListState(position?.first ?: 0,position?.second ?: 0)
        val graphScroll=rememberScrollState(pane.horizontal)
        DisposableEffect(pane,shownPage){
            onDispose {
                pane.positions[shownPage]=list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
                if(shownPage=="提交图")pane.horizontal=graphScroll.value
            }
        }
        val lanes=if(shownPage=="提交图")remember(data.commits){data.commits.maxOfOrNull {maxOf(it.before.size,it.after.size)} ?: 1} else 1
        val staged=if(shownPage=="变更")remember(data.changes){data.changes.filter {it.index!=null}} else emptyList()
        val unstaged=if(shownPage=="变更")remember(data.changes){data.changes.filter {it.worktree!=null}} else emptyList()
        val locale=LocalConfiguration.current.locales[0]
        val dates=remember(locale){DateFormat.getDateInstance(DateFormat.SHORT,locale)}
        val density=LocalDensity.current
        val title=workspaceBody()
        val meta=workspaceMeta()
        val compactRows=compact=="开"
        val targetHeight=with(density){
            maxOf(if(compactRows)48.dp else 66.dp,title.lineHeight.toDp()+maxOf(meta.lineHeight.toDp(),15.sp.toDp()+6.dp)+(if(compactRows)5.dp else 14.dp))
        }
        val rowHeight=animateDpAsState(targetHeight,panelSpring(),label="提交图行距")
        LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(bottom=LocalDockInset.current+64.dp)){
            when(shownPage){
                "提交图"->{
                    item {GitSection(uiString(R.string.work_commit_history),null,if(compact=="开")uiString(R.string.work_standard_view) else uiString(R.string.work_compact_view)){compact=if(compact=="开")"关" else "开"}}
                    if(data.commits.isEmpty())item {
                        Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
                            WorkspaceEmpty("history",uiString(R.string.work_no_commits_yet),uiString(R.string.work_stage_files_to_make_your_first))
                            WorkbenchButton({page="变更"}){Text(uiString(R.string.work_view_changes))}
                        }
                    }
                    items(data.commits,key={it.id},contentType={"commit"}){node->CommitRow(node,data.branch,dates,compactRows,rowHeight.value,lanes,graphScroll,!running,
                        click={detail=node},select={action->
                            when(action){
                                "查看提交详情"->detail=node
                                "复制提交 SHA"->copyWorkspaceText(ws.context,uiString(R.string.work_commit_sha),node.id)
                                else->prompt=GitPrompt(action,node.id,node.title)
                            }
                        })}
                    if(data.commits.size==limit)item {WorkbenchButton({limit+=100},Modifier.fillMaxWidth(),enabled=!running){Text(uiString(R.string.work_load_more_commits))}}
                }
                "变更"->if(data.changes.isEmpty()){
                    item("empty"){WorkspaceEmpty("check",uiString(R.string.work_clean_workspace),uiString(R.string.work_nothing_to_commit),incomingPanelAction().animateItem())}
                }else{
                    item("index"){GitSection(uiString(R.string.work_staged),staged.size,uiString(R.string.work_commit_action),staged.isNotEmpty() && !running){prompt=GitPrompt("提交暂存内容")}}
                    // One stable key follows a file between sections. A file present in
                    // both gets a second key only for its extra index row.
                    items(staged,key={if(it.worktree==null)"file/"+it.path else "index/"+it.path},contentType={"change"}){change->
                        ChangeRow(change,true,!running,changeMotion(handoff,transfer?.takeIf {it.staged && change.path in it.paths}),
                            {inspect(change.diffRequest("暂存区"))},{execute(uiString(R.string.work_unstaged),list,GitTransfer(false,setOf(change.path))){git.stage(change.path,false,change.indexFrom)}})}
                    item("work"){
                        Box(changeMotion(handoff)){
                            GitSection(uiString(R.string.work_workspace),unstaged.size,uiString(R.string.work_stage_all),unstaged.isNotEmpty() && !running){
                                execute(uiString(R.string.work_staged_working_tree_changes),list,GitTransfer(true,unstaged.mapTo(hashSetOf()){it.path})){git.useRepo {g->g.add().addFilepattern(".").call();g.add().setUpdate(true).addFilepattern(".").call()}}
                            }
                        }
                    }
                    items(unstaged,key={"file/"+it.path},contentType={"change"}){change->
                        ChangeRow(change,false,!running,changeMotion(handoff,transfer?.takeIf {!it.staged && change.path in it.paths}),
                            {inspect(change.diffRequest("工作区"))},{execute(uiString(R.string.work_staged_state),list,GitTransfer(true,setOf(change.path))){git.stage(change.path,true,change.worktreeFrom)}})}
                }
                "分支"->{
                    item {GitSection(uiString(R.string.work_local_branches),data.branches.size,uiString(R.string.work_new_branch),!running && data.commits.isNotEmpty()){prompt=GitPrompt("新建分支")}}
                    if(data.branches.isEmpty())item {WorkspaceEmpty("graph",uiString(R.string.work_current_branch)+data.branch,uiString(R.string.work_create_or_switch_branches_after_the))}
                    items(data.branches,key={it}){branch->GitActionsRow("graph",branch,if(branch==data.branch)uiString(R.string.work_branch_current) else uiString(R.string.work_local_branches),
                        if(branch==data.branch)listOf("重命名分支") else listOf("切换分支","合并到当前分支","重命名分支","删除分支"),!running,active=branch==data.branch){prompt=GitPrompt(it,branch)}}
                    if(data.trackingBranches.isNotEmpty())item {GitSection(uiString(R.string.work_remote_branches),data.trackingBranches.size)}
                    items(data.trackingBranches,key={"remote/"+it}){branch->GitActionsRow("graph",branch,uiString(R.string.work_remote_branches),listOf("检出远程分支"),!running){
                        prompt=GitPrompt(it,branch)
                    }}
                }
                "远程"->{
                    item {GitSection(uiString(R.string.work_remotes),data.remotes.size,uiString(R.string.work_add_remote),!running){prompt=GitPrompt("添加远程")}}
                    if(data.remotes.isEmpty())item {WorkspaceEmpty("cloud",uiString(R.string.work_no_remotes),uiString(R.string.work_add_an_https_url_to_fetch))}
                    items(data.remotes,key={it.name}){remote->GitActionsRow("cloud",remote.name,remote.url,listOf("获取","拉取","推送","编辑远程","移除远程"),!running,primary="拉取"){
                        prompt=GitPrompt(it,remote.name,remote.url)
                    }}
                }
                "储藏"->{
                    item {GitSection(uiString(R.string.work_stashes),data.stashes.size,uiString(R.string.work_new_stash),!running && data.changes.isNotEmpty() && data.commits.isNotEmpty()){prompt=GitPrompt("新建储藏")}}
                    if(data.stashes.isEmpty())item {WorkspaceEmpty("save",uiString(R.string.work_no_stashes),uiString(R.string.work_save_changes_and_untracked_files_for))}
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
        val field=when(action){"创建标签"->uiString(R.string.work_tag_name);"从此创建分支","从此创建并切换分支","新建分支","重命名分支","检出远程分支"->uiString(R.string.work_branch_name);"提交暂存内容"->uiString(R.string.work_commit_message_field);"新建储藏"->uiString(R.string.work_description_optional);"添加远程"->uiString(R.string.work_remote_name);"编辑远程"->uiString(R.string.work_https_url);else->null}
        val message=when(action){
            "提交暂存内容"->uiString(R.string.work_commit_to_staged_files, data?.changes.orEmpty().count {it.index!=null}, data?.branch.orEmpty())
            "从此创建分支","从此创建并切换分支","创建标签"->p.label+"\n"+p.target.take(12)
            "新建分支"->uiString(R.string.work_create_and_switch_to_a_branch, data?.branch.orEmpty())
            "合并到当前分支"->p.target+" → "+data?.branch
            "推送","拉取"->p.target+" · "+(if(data?.trackingRemote==p.target)data.trackingBranch else null).orEmpty().ifBlank {data?.branch.orEmpty()}
            "应用储藏"->p.label+uiString(R.string.work_nrestore_changes_and_keep_the_stash)
            "弹出储藏"->p.label+uiString(R.string.work_ndrop_the_stash_only_if_the)
            "删除储藏"->p.label+uiString(R.string.work_nthis_stash_cannot_be_restored_from)
            "移除远程"->p.target+uiString(R.string.work_nremove_this_remote_from_the_local)
            "删除分支"->p.target+uiString(R.string.work_nonly_merged_local_branches_can_be)
            "新建储藏"->uiString(R.string.work_includes_staged_unstaged_and_untracked_files)
            else->if(field==null)p.target else ""
        }
        WorkspaceDialog(onDismissRequest={prompt=null},title=workLabel(action),text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(message.isNotEmpty())Text(message,style=workspaceBody(),color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(field!=null)Field(value,{value=it},field)
            if(action=="添加远程")Field(url,{url=it},uiString(R.string.work_https_url))
        }},confirmButton={WorkbenchButton({
            prompt=null
            execute(uiString(R.string.work_git_action_done, workLabel(action))){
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
        },enabled=!running && (field==null || value.isNotBlank() || action=="新建储藏") && (action!="添加远程" || url.isNotBlank())){Text(when(action){"新建分支"->uiString(R.string.work_create_and_switch);"提交暂存内容"->uiString(R.string.work_commit_action);else->uiString(R.string.work_confirm)})}},
            dismissButton={WorkbenchButton({prompt=null}){Text(uiString(R.string.work_cancel))}})
    }}
    DialogRequest(detail){node->CommitDetails(git,node,::inspect){detail=null}}
}

@Composable private fun GitSection(title:String,count:Int?,action:String?=null,enabled:Boolean=true,onAction:()->Unit={}){
    Row(Modifier.fillMaxWidth().then(incomingPanelAction()).heightIn(min=48.dp).padding(start=12.dp,end=4.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Text(title,Modifier.weight(1f,fill=false).semantics {heading()},style=workspaceBody().copy(fontWeight=FontWeight.SemiBold))
            if(count!=null)ChatSwap(count){WorkspaceBadge(it.toString())}
        }
        if(action!=null)WorkbenchButton(onAction,enabled=enabled){Text(action,style=workspaceMeta())}
    }
}

@Composable private fun LazyItemScope.changeMotion(handoff:Boolean,flight:GitTransfer?=null):Modifier{
    if(handoff)return Modifier
    val position=Modifier.animateItem(fadeInSpec=tween(150),placementSpec=tween(255),fadeOutSpec=tween(105))
    if(flight==null)return position
    val paper=workspacePaper()
    val accent=MaterialTheme.colorScheme.primary
    val outline=workspaceShape()
    return position.zIndex(1f).graphicsLayer {
        shape=outline
        clip=true
        shadowElevation=4.dp.toPx()*flight.lift.value
    }.drawBehind {
        val lift=flight.lift.value
        drawRect(paper.copy(alpha=lift))
        drawRect(accent.copy(alpha=.085f*lift))
    }
}

@Composable private fun ChangeRow(change:GitChange,staged:Boolean,enabled:Boolean,modifier:Modifier,diff:()->Unit,toggle:()->Unit){
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClickLabel=uiString(R.string.work_view_diff),enabled=enabled,onClick=diff)
        .heightIn(min=60.dp).padding(start=12.dp,end=4.dp,top=3.dp,bottom=3.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        MovingChangeLabel(change,if(staged)"暂存区" else "工作区",Modifier.weight(1f))
        Box(incomingPanelAction()){ActionIcon(if(staged)"undo" else "plus",(if(staged)uiString(R.string.work_unstage) else uiString(R.string.work_stage))+change.path,enabled,toggle)}
    }
}

@Composable private fun GitActionsRow(icon:String,title:String,subtitle:String,actions:List<String>,enabled:Boolean,
    primary:String?=null,active:Boolean=false,select:(String)->Unit){
    var open by remember {mutableStateOf(false)}
    val colors=MaterialTheme.colorScheme
    BasicComponent(
        modifier=Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .then(if(active)Modifier.background(colors.primary.copy(alpha=.065f)) else Modifier).heightIn(min=60.dp),
        enabled=enabled,onClick={open=true},
        insideMargin=PaddingValues(start=12.dp,end=4.dp,top=5.dp,bottom=5.dp),
        startAction={WorkspaceIcon(icon,Modifier.padding(end=10.dp))},
        endActions={
            if(primary!=null)ActionIcon("down",workLabel(primary)+" "+title,enabled){select(primary)}
            if(active)Glyph("check",16,tint=colors.primary)
            Box{
                ActionIcon("more",title+uiString(R.string.work_actions),enabled){open=true}
                WorkbenchMenu(open,{open=false},actions.map {a->WorkbenchChoice(workLabel(a),enabled=enabled){select(a)}},alignEnd=true)
            }
        }){
        Column(Modifier.fillMaxWidth().padding(end=8.dp)){
            Text(title,style=workspaceBody(),maxLines=1,overflow=TextOverflow.MiddleEllipsis)
            Text(subtitle,style=workspaceMeta(),maxLines=2,overflow=TextOverflow.Ellipsis,
                color=if(active)colors.primary else colors.onSurfaceVariant)
        }
    }
}

@Composable private fun CommitRow(node:GitNode,branch:String,dates:DateFormat,compact:Boolean,height:androidx.compose.ui.unit.Dp,lanes:Int,scroll:ScrollState,
    enabled:Boolean,click:()->Unit,select:(String)->Unit){
    val scheme=MaterialTheme.colorScheme
    val current=branch in node.refs
    val title=workspaceBody()
    val meta=workspaceMeta().copy(fontSize=11.sp)
    val refs=remember(node.refs,branch){
        val first=if(current)branch else node.refs.firstOrNull().orEmpty()
        if(node.refs.size>1)"$first +"+(node.refs.size-1) else first
    }
    var menu by remember(node.id){mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().combinedClickable(onLongClickLabel=uiString(R.string.work_commit_actions),onLongClick={menu=true},
        onClickLabel=uiString(R.string.work_view_commit_details),onClick=click).height(height).padding(start=5.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
        CommitLanes(node,current,lanes,scroll)
        Column(Modifier.weight(1f).padding(horizontal=6.dp),verticalArrangement=Arrangement.spacedBy(if(compact)1.dp else 4.dp)){
            Text(node.title,maxLines=1,overflow=TextOverflow.Ellipsis,style=title)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                Text(node.id.take(7),fontFamily=FontFamily.Monospace,style=meta,maxLines=1,color=scheme.primary)
                if(refs.isNotEmpty())WorkspaceBadge(refs,Modifier.widthIn(max=100.dp),
                    tint=if(current)scheme.primary else scheme.onSurfaceVariant)
                if(!compact){
                    val date=remember(node.time,dates){dates.format(Date(node.time))}
                    Text(node.author+" · "+date,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,
                        style=meta,color=scheme.onSurfaceVariant)
                }
            }
        }
        Box{
            ActionIcon("more",uiString(R.string.work_commit_actions_for)+node.id.take(7)){menu=true}
            WorkbenchMenu(menu,{menu=false},listOf("查看提交详情","复制提交 SHA","从此创建分支","从此创建并切换分支","创建标签").map {
                WorkbenchChoice(workLabel(it),enabled=enabled || it=="查看提交详情" || it=="复制提交 SHA"){select(it)}
            },alignEnd=true)
        }
    }
}

// Keep all rows on the same scroll offset. Cache Bézier paths in layout coordinates
// so dragging a wide graph does not allocate a path for every lane on each frame.
@Composable private fun CommitLanes(node:GitNode,current:Boolean,lanes:Int,scroll:ScrollState){
    val scheme=MaterialTheme.colorScheme
    val colors=remember(scheme){listOf(scheme.primary,scheme.tertiary,scheme.secondary,scheme.onSurfaceVariant)}
    Box(Modifier.width((16+lanes.coerceAtMost(5)*13).dp).horizontalScroll(scroll)){
        Spacer(Modifier.width((16+lanes*13).dp).fillMaxHeight().drawWithCache {
            val lane=node.before.indexOf(node.id).coerceAtLeast(0)
            fun x(i:Int)=(14+i*13).dp.toPx()
            val mid=size.height/2
            val paths=List(colors.size){Path()}
            val stroke=Stroke(1.8.dp.toPx())
            fun edge(i:Int,j:Int,from:Float,to:Float){
                val c=(from+to)/2
                paths[j%colors.size].apply {moveTo(x(i),from);cubicTo(x(i),c,x(j),c,x(j),to)}
            }
            node.before.forEachIndexed {i,id->
                val j=node.after.indexOf(id)
                if(id==node.id){if(node.hasChild)edge(i,i,0f,mid)} else if(j>=0)edge(i,j,0f,size.height)
            }
            node.parents.forEach {p->val j=node.after.indexOf(p);if(j>=0)edge(lane,j,mid,size.height)}
            val center=Offset(x(lane),mid)
            val color=colors[lane%colors.size]
            onDrawBehind {
                paths.forEachIndexed {i,path->if(!path.isEmpty)drawPath(path,colors[i].copy(alpha=.68f),style=stroke)}
                if(current)drawCircle(color.copy(alpha=.14f),10.dp.toPx(),center)
                drawCircle(scheme.surface,6.5.dp.toPx(),center)
                drawCircle(color,5.dp.toPx(),center)
                if(node.parents.size>1)drawCircle(scheme.surface,2.5.dp.toPx(),center)
            }
        })
    }
}
