package com.alky.aide

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Checkbox

private class BranchFold(val path:String,val opening:Boolean,val snapshot:ProjectRows,from:Float){
    val reveal=Animatable(from)
}

// Read the single animation clock during measurement. Siblings always start
// exactly where the visible portion of the branch ends, even on reversal.
private fun Modifier.foldRow(fold:BranchFold,index:Int,count:Int)=clipToBounds().layout {measurable,constraints->
    val row=measurable.measure(constraints)
    val overlap=minOf(count,3)
    val shown=((count+overlap-1)*fold.reveal.value-index).div(overlap).coerceIn(0f,1f)
    val height=kotlin.math.round(row.height*shown).toInt()
    layout(row.width,height){
        if(height>0)row.placeRelativeWithLayer(0,0){
            alpha=shown
            translationY=(shown-1f)*8.dp.toPx()
        }
    }
}

@Composable internal fun ProjectTreeList(
    ws:Workspace,state:ProjectTreeState,current:String,directory:String,revision:Int,active:Boolean,
    preview:Boolean,query:String,browse:(String)->Unit,open:(String)->Unit,
    selection:WorkspaceSelection?=null,request:((FileRequest)->Unit)?=null,contextRows:Int=6
){
    val searching=query.isNotBlank()
    LaunchedEffect(active,current){
        if(active)state.follow(current,directory)
    }
    val expanded=state.expanded
    LaunchedEffect(active,revision,state.refresh,expanded){
        if(active)state.load(ws,revision,expanded)
    }
    var hits by remember {mutableStateOf<List<ProjectEntry>?>(null)}
    var searchError by remember {mutableStateOf<String?>(null)}
    LaunchedEffect(active,query,revision,state.refresh){
        if(!active)return@LaunchedEffect
        searchError=null
        if(!searching){hits=null;return@LaunchedEffect}
        hits=null
        delay(140)
        try {hits=ws.findProjectFiles(query)}
        catch(e:CancellationException){throw e}
        catch(e:Exception){searchError=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_search_failed)}
    }
    val rows=state.rows
    val error=if(searching)searchError else state.error
    var fold by remember(state,active,revision,state.refresh,searching,current){mutableStateOf<BranchFold?>(null)}
    val transition=fold?.takeIf {it.opening==(it.path in expanded)}
    val ready=transition!=null && rows!=null &&
        transition.opening==(transition.path in rows.children || transition.path in rows.errors)
    val shown=when {
        transition==null->rows
        transition.opening && ready->rows
        else->transition.snapshot
    }
    val limit=(LocalConfiguration.current.screenHeightDp/(if(preview)40 else 48)+3).coerceIn(10,48)
    val branch=remember(shown,transition,limit){
        if(shown!=null && transition!=null)FoldingEntries(shown,transition.path,limit) else null
    }
    LaunchedEffect(transition,ready){
        if(transition==null || !ready)return@LaunchedEffect
        if(branch!=null && branch.count>0)
            transition.reveal.animateTo(if(transition.opening)1f else 0f,tween(if(transition.opening)235 else 195))
        if(fold===transition)fold=null
    }
    val entries=if(searching)hits else branch ?: rows?.entries
    if(error!=null){
        DeviceRetry(uiString(R.string.work_reload_folder),error){state.changed(null,null)}
        return
    }
    if(entries==null){
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
            var slow by remember {mutableStateOf(false)}
            LaunchedEffect(Unit){delay(170);slow=true}
            if(slow)DeviceNotice(if(searching)uiString(R.string.work_searching) else uiString(R.string.work_loading_folder))
        }
        return
    }
    if(entries.isEmpty()){
        if(searching)WorkspaceEmpty("search",uiString(R.string.work_no_matching_files)) else WorkspaceEmpty("files",uiString(R.string.work_empty_folder))
        return
    }
    val suggested=if(searching || rows==null)0 else rows.indexOf(state.anchor).takeIf {it>=0}
        ?: (rows.indexOf(current)-contextRows).coerceAtLeast(0)
    val treeScroll=rememberLazyListState(suggested)
    val searchScroll=rememberLazyListState()
    val scroll=if(searching)searchScroll else treeScroll
    val gesture=LocalTouch.current
    val focus=state.focus
    LaunchedEffect(active,focus,rows,searching){
        if(!active || rows==null || searching || focus==null)return@LaunchedEffect
        val at=if(focus.isEmpty())0 else rows.indexOf(focus)
        if(at<0)return@LaunchedEffect
        val start=(at-contextRows).coerceAtLeast(0)
        if(focus!=current && kotlin.math.abs(scroll.firstVisibleItemIndex-start)<18)
            scroll.animateScrollToItem(start)
        else scroll.scrollToItem(start)
        state.focus=null
    }
    LaunchedEffect(active,scroll,searching){
        if(active && !searching)snapshotFlow {scroll.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String}
            .collect {if(it!=null)state.anchor=it}
    }
    val bottom=if(preview)6.dp else LocalDockInset.current+64.dp
    val pad=if(preview)WorkbenchGutter else 0.dp
    val top=if(preview)6.dp else 0.dp
    LazyColumn(Modifier.fillMaxSize(),state=scroll,contentPadding=PaddingValues(pad,top,pad,bottom)){
        itemsIndexed(entries,key={_,entry->entry.path},contentType={_,entry->entry.directory}){index,entry->
            val path=entry.path
            val folder=entry.directory
            val unfolded=folder && path in expanded
            val checked=if(selection!=null)!folder && selection.contains(path) else current==path
            val label=if(!folder)uiString(R.string.work_open_editor) else if(unfolded)uiString(R.string.work_collapse_folder) else uiString(R.string.work_expand_folder)
            val menu= !preview && selection==null && request!=null
            var popup by remember(path){mutableStateOf(false)}
            var menuUsed by remember(path){mutableStateOf(false)}
            fun visit(){
                if(folder){
                    gesture?.play(TouchCue.Detent)
                    if(active && !searching && shown!=null){
                        val from=fold?.takeIf {it.path==path}?.reveal?.value ?: if(unfolded)1f else 0f
                        fold=BranchFold(path,!unfolded,shown,from)
                    }
                    browse(state.toggle(path))
                }else if(selection!=null)selection.toggle(path) else open(path)
            }
            fun showMenu(){menuUsed=true;popup=true;gesture?.play(TouchCue.Open)}
            val action=when{
                selection!=null && !folder->Modifier.toggleable(checked,role=Role.Checkbox){visit()}
                menu->Modifier.combinedClickable(onLongClickLabel=uiString(R.string.work_item_actions),onLongClick=::showMenu,
                    onClickLabel=label,onClick=::visit)
                else->Modifier.clickable(onClickLabel=label,onClick=::visit)
            }
            val rowMotion=if(transition!=null && branch!=null && index-branch.first in 0 until branch.count)
                Modifier.foldRow(transition,index-branch.first,branch.count) else Modifier
            val colors=MaterialTheme.colorScheme
            val tint=animateColorAsState(colors.primary.copy(alpha=if(checked).102f else 0f),
                tween(150),label="树行选中")
            val rowHeight=if(preview && !searching)40.dp else 48.dp
            val arrival=if(preview)Modifier else Modifier.workspaceArrival(index+1)
            Row(rowMotion.then(arrival).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .drawBehind {drawRect(tint.value)}
                .semantics {
                    if(folder)stateDescription=if(unfolded)uiString(R.string.work_expanded) else uiString(R.string.work_collapsed)
                    if(selection==null)selected=checked
                }.then(action).heightIn(min=rowHeight)
                .padding(start=if(searching)10.dp else 4.dp,end=if(menu)0.dp else 8.dp),
                verticalAlignment=Alignment.CenterVertically){
                if(!searching){
                    TreeIndent(entry,shown,unfolded,preview)
                }
                MovingFileLabel(path,folder,preview,Modifier.weight(1f),showPath=searching)
                if(folder && unfolded){
                    val failure=rows?.errors?.get(path)
                    if(failure!=null)Text(uiString(R.string.work_cannot_read),color=colors.error,style=workspaceMeta())
                    else if(rows?.children?.get(path)?.isEmpty()==true)
                        Text(uiString(R.string.work_folder_empty),color=colors.onSurfaceVariant,style=workspaceMeta())
                }
                if(selection!=null && !folder){
                    Box(Modifier.size(40.dp).clearAndSetSemantics {},contentAlignment=Alignment.Center){
                        Checkbox(state=if(checked)ToggleableState.On else ToggleableState.Off,onClick=null)
                    }
                }else if(selection==null){
                    Row(incomingPanelAction(),verticalAlignment=Alignment.CenterVertically){
                        if(!folder)ProjectMarks(path,state)
                        if(checked){
                            Spacer(Modifier.width(4.dp))
                            Glyph("check",16,tint=colors.primary)
                        }
                        if(menu)Box{
                            ActionIcon("more",uiString(R.string.work_actions_for)+path.substringAfterLast('/')){showMenu()}
                            if(menuUsed)WorkbenchMenu(popup,{popup=false},buildList {
                                fun ask(action:FileAction){request(FileRequest(action,path,folder))}
                                add(WorkbenchChoice(label){visit()})
                                add(WorkbenchChoice(uiString(R.string.work_details)){ask(FileAction.INFO)})
                                add(WorkbenchChoice(uiString(R.string.work_copy_relative_path)){copyWorkspaceText(ws.context,uiString(R.string.work_relative_path),path)})
                                add(WorkbenchChoice(uiString(R.string.work_rename_or_move)){ask(FileAction.MOVE)})
                                if(folder)add(WorkbenchChoice(uiString(R.string.work_new_folder)){ask(FileAction.MKDIR)})
                                else add(WorkbenchChoice(uiString(R.string.work_copy_file)){ask(FileAction.COPY)})
                                add(WorkbenchChoice(uiString(R.string.work_delete)){ask(FileAction.DELETE)})
                            },alignEnd=true)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun RowScope.TreeIndent(entry:ProjectEntry,rows:ProjectRows?,expanded:Boolean,preview:Boolean){
    val ink=MaterialTheme.colorScheme.onSurfaceVariant
    val ancestors=remember(entry.path){projectAncestors(entry.path)}
    val step=if(preview)12.dp else 14.dp
    val shown=ancestors.size.coerceAtMost(if(LocalDensity.current.fontScale>1.15f)4 else 6)
    val guides=remember(rows,ancestors,shown){
        // A level continues if the child on this path has a following sibling.
        BooleanArray(shown){i->
            val child=ancestors.getOrNull(i+ancestors.size-shown+1)
            child!=null && child !in rows?.last.orEmpty()
        }
    }
    val last=entry.path in rows?.last.orEmpty()
    val hasChildren=expanded && !rows?.children?.get(entry.path).isNullOrEmpty()
    Box(Modifier.width(step*shown+22.dp).height(if(preview)40.dp else 48.dp).drawBehind {
        val stroke=1.dp.toPx()
        val mid=size.height/2
        val gap=step.toPx()
        val center=11.dp.toPx()
        val rule=ink.copy(alpha=.23f)
        for(i in guides.indices){
            val x=center+i*gap
            if(i==guides.lastIndex){
                drawLine(rule,Offset(x,0f),Offset(x,if(last)mid else size.height),stroke)
                val elbow=if(entry.directory)x+gap-6.dp.toPx() else size.width-5.dp.toPx()
                drawLine(rule,Offset(x,mid),Offset(elbow,mid),stroke)
            }else if(guides[i])drawLine(rule,Offset(x,0f),Offset(x,size.height),stroke)
        }
        if(hasChildren){
            val x=center+shown*gap
            drawLine(rule,Offset(x,mid+8.dp.toPx()),Offset(x,size.height),stroke)
        }
    },contentAlignment=Alignment.CenterEnd){
        if(entry.directory){
            val angle=animateFloatAsState(if(expanded)90f else 0f,panelSpring(),label="树枝展开")
            Box(Modifier.width(22.dp).graphicsLayer {rotationZ=angle.value},contentAlignment=Alignment.Center){
                Glyph("right",15,tint=ink)
            }
        }
    }
}

@Composable private fun ProjectMarks(path:String,state:ProjectTreeState){
    val tree=state.git ?: return
    val change=state.marks[path]
    when {
        change!=null->{
            change.index?.let {GitStatusMark(it,"暂存区")}
            change.worktree?.let {GitStatusMark(it,"工作区")}
        }
        path in tree.tracked->GitStatusMark("已跟踪")
        path in tree.ignored || tree.ignored.isNotEmpty() && projectAncestors(path).any {it in tree.ignored}->GitStatusMark("已忽略")
    }
}
