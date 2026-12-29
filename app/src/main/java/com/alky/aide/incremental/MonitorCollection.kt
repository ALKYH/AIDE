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
    WorkspaceSurface(Modifier.padding(top=4.dp,bottom=6.dp)){
        BasicComponent(
            modifier=Modifier.semantics {
                if(!empty)stateDescription=if(expanded)"已展开" else "已收起"
            },
            insideMargin=PaddingValues(start=WorkbenchGutter,end=2.dp,top=6.dp,bottom=6.dp),
            endActions={
                ActionIcon("plus","添加监控文件",!busy,add)
                ActionIcon("chat","选择文件加入对话",!busy && !empty,inject)
            },
            onClick=if(empty)null else ({
                expanded=!expanded
                touch?.play(if(expanded)TouchCue.Open else TouchCue.Close)
            })
        ){
            Column {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                    Text("监控文件",style=workspaceBody(),color=colors.onSurface,fontWeight=FontWeight.SemiBold,maxLines=1)
                    ChatSwap(paths.size,align=Alignment.Center){WorkspaceBadge(it.toString())}
                    if(!empty)Box(Modifier.graphicsLayer {rotationZ=angle.value}){
                        Glyph("down",16,tint=colors.onSurfaceVariantSummary)
                    }
                }
                Text(if(empty)"助手写入后自动收录" else "选择文件加入对话",style=workspaceMeta(),color=colors.onSurfaceVariantSummary,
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
                                    endActions={ActionIcon("close","移出监控 "+name,!busy){remove(path)}},
                                    onClick={open(path)}
                                ){
                                    Column {
                                        Text(name,style=workspaceBody(),color=colors.onSurface,
                                            maxLines=1,overflow=TextOverflow.MiddleEllipsis)
                                        Text(path.deviceParent().deviceLabel(roots).ifEmpty {"工作区根目录"},
                                            style=workspaceMeta(),color=colors.onSurfaceVariantSummary,
                                            maxLines=1,overflow=TextOverflow.MiddleEllipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(start=WorkbenchGutter,end=2.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("移出监控不会删除文件",Modifier.weight(1f).padding(vertical=7.dp),
                        style=workspaceMeta(),color=colors.onSurfaceVariantSummary)
                    if(lastPage>0){
                        ActionIcon("back","上一页监控文件",page>0){requestedPage=page-1;touch?.play(TouchCue.Detent)}
                        Text("${page+1} / ${lastPage+1}",style=workspaceMeta(),color=colors.onSurfaceVariantSummary)
                        ActionIcon("right","下一页监控文件",page<lastPage){requestedPage=page+1;touch?.play(TouchCue.Detent)}
                    }
                }
            }
        }
    }
}
