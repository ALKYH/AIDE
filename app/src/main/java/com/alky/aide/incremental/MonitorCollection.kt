package com.alky.aide

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal class MonitorActions(val paths:List<String>,val saving:Boolean,val add:()->Unit,
    val inject:()->Unit,val remove:(String)->Unit)

private const val monitorPageSize=3

@Composable internal fun MonitorCollection(
    journal:DeviceJournal,paths:List<String>,roots:Map<String,String>,busy:Boolean,
    add:()->Unit,inject:()->Unit,remove:(String)->Unit,open:(String)->Unit
){
    val colors=MiuixTheme.colorScheme
    val touch=LocalTouch.current
    val empty=paths.isEmpty()
    var expanded by rememberSaveable(journal,empty){mutableStateOf(false)}
    var requestedPage by rememberSaveable(journal,empty){mutableIntStateOf(0)}
    val lastPage=(paths.size-1).coerceAtLeast(0)/monitorPageSize
    val page=requestedPage.coerceAtMost(lastPage)
    if(requestedPage!=page)SideEffect {requestedPage=page}
    val angle=animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="监控文件")
    Column(Modifier.fillMaxWidth()){
        BasicComponent(
            modifier=Modifier.semantics {
                if(!empty)stateDescription=if(expanded)uiString(R.string.work_expanded) else uiString(R.string.work_collapsed_state)
            },
            insideMargin=PaddingValues(start=12.dp,end=2.dp,top=7.dp,bottom=7.dp),
            startAction={WorkspaceIcon("files",Modifier.padding(end=10.dp),compact=true)},
            endActions={
                ActionIcon("plus",uiString(R.string.work_add_tracked_files),!busy,add)
                ActionIcon("chat",uiString(R.string.work_add_files_to_chat),!busy && !empty,inject)
            },
            onClick=if(empty)null else ({
                expanded=!expanded
                touch?.play(if(expanded)TouchCue.Open else TouchCue.Close)
            })
        ){
            Column {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                    Text(uiString(R.string.work_tracked_files),Modifier.weight(1f,fill=false),overflow=TextOverflow.Ellipsis,style=workspaceBody(),color=colors.onSurface,fontWeight=FontWeight.SemiBold,maxLines=1)
                    ChatSwap(paths.size,align=Alignment.Center){WorkspaceBadge(it.toString())}
                    if(!empty)Box(Modifier.graphicsLayer {rotationZ=angle.value}){
                        Glyph("down",16,tint=colors.onSurfaceVariantSummary)
                    }
                }
                Text(if(empty)uiString(R.string.work_assistant_edits_are_added_automatically) else uiString(R.string.work_add_files_to_chat),style=workspaceMeta(),color=colors.onSurfaceVariantSummary,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        PanelExpansion(expanded && !empty){
            Column {
                // Keep the parent change list as the only vertical scroll surface.
                PanelSwap(page,Modifier.fillMaxWidth(),direction={from,to->to-from}){shown->
                    Column {
                        val start=shown*monitorPageSize
                        for(index in start until minOf(start+monitorPageSize,paths.size)){
                            val path=paths[index]
                            val name=path.substringAfterLast('/')
                            key(path){
                                BasicComponent(
                                    insideMargin=PaddingValues(start=12.dp,end=2.dp,top=2.dp,bottom=2.dp),
                                    startAction={WorkspaceFileIcon(name,false,Modifier.padding(end=10.dp),compact=true)},
                                    endActions={ActionIcon("close",uiString(R.string.work_stop_tracking)+name,!busy){remove(path)}},
                                    onClick={open(path)}
                                ){
                                    Column {
                                        Text(name,style=workspaceBody(),color=colors.onSurface,
                                            maxLines=1,overflow=TextOverflow.MiddleEllipsis)
                                        Text(path.deviceParent().deviceLabel(roots).ifEmpty {uiString(R.string.work_workspace_root)},
                                            style=workspaceMeta(),color=colors.onSurfaceVariantSummary,
                                            maxLines=1,overflow=TextOverflow.MiddleEllipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(start=WorkbenchGutter,end=2.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(uiString(R.string.work_removing_a_file_here_keeps_it),Modifier.weight(1f).padding(vertical=7.dp),
                        style=workspaceMeta(),color=colors.onSurfaceVariantSummary)
                    if(lastPage>0){
                        ActionIcon("back",uiString(R.string.work_previous_tracked_files),page>0){requestedPage=page-1;touch?.play(TouchCue.Detent)}
                        Text("${page+1} / ${lastPage+1}",style=workspaceMeta(),color=colors.onSurfaceVariantSummary)
                        ActionIcon("right",uiString(R.string.work_next_tracked_files),page<lastPage){requestedPage=page+1;touch?.play(TouchCue.Detent)}
                    }
                }
            }
        }
    }
}
