package com.alky.aide

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// A short round trip through a project diff should not rebuild a lazy Git
// viewport on the first frame of Back. Stop measuring the hidden list, disable
// its input and release it entirely when the user stays in the diff.
@Composable internal fun WorkspacePageSwap(target:String,returnToGit:Boolean,modifier:Modifier,
    immediate:Boolean,content:@Composable (String)->Unit){
    val inspecting=returnToGit && target=="差异"
    PanelSwap(if(inspecting)"Git" else target,modifier,immediate=immediate,fixedSize=true,direction={from,to->
        when {to=="差异"->1;from=="差异"->-1;to=="编辑器"->1;from=="编辑器"->-1;to=="Git"->1;else->-1}
    }){mode->
        if(mode!="Git"){
            content(mode)
            return@PanelSwap
        }
        var keep by remember {mutableStateOf(!inspecting)}
        LaunchedEffect(inspecting){
            if(inspecting)kotlinx.coroutines.delay(12_000)
            keep=!inspecting
        }
        val blend=animateFloatAsState(if(inspecting)1f else 0f,if(inspecting)panelSpring() else panelDismiss(),label="变更详情")
        val hidden by remember(blend){derivedStateOf {blend.value>=1f}}
        val departing by remember(blend){derivedStateOf {blend.value>0f}}
        val rtl=if(androidx.compose.ui.platform.LocalLayoutDirection.current==androidx.compose.ui.unit.LayoutDirection.Rtl)-1 else 1
        Box(Modifier.fillMaxSize().clipToBounds()){
            if(!inspecting || keep){
                val placement=when{
                    inspecting && hidden->Modifier.clearAndSetSemantics {}.layout {_,_->layout(0,0){}}
                    else->Modifier.graphicsLayer {
                        val p=blend.value.coerceIn(0f,1f)
                        alpha=1f-p
                        translationX=-rtl*p*size.width/12f
                    }.then(if(inspecting)Modifier.blockExitingPanel() else Modifier)
                }
                Box(placement){
                    CompositionLocalProvider(LocalPanelActive provides (LocalPanelActive.current && !inspecting)){content("Git")}
                }
            }
            if(inspecting || departing){
                Box(Modifier.graphicsLayer {
                    val p=blend.value.coerceIn(0f,1f)
                    alpha=p
                    translationX=rtl*(1f-p)*size.width/6f
                }.then(if(inspecting)Modifier else Modifier.blockExitingPanel())){
                    CompositionLocalProvider(LocalPanelActive provides (LocalPanelActive.current && inspecting)){content("差异")}
                }
            }
        }
    }
}

internal fun gitLetter(status:String)=when(status){
    "未跟踪"->"U";"新增"->"A";"修改"->"M";"删除"->"D";"重命名"->"R";"复制"->"C"
    "冲突"->"!";"已忽略"->"I";"已跟踪"->"=";else->"?"
}

@Composable internal fun GitStatusMark(status:String,layer:String=""){
    val colors=MaterialTheme.colorScheme
    val ink=when(status){"删除","冲突"->colors.error;"已跟踪","已忽略"->colors.onSurfaceVariant;else->colors.primary}
    Box(Modifier.padding(horizontal=2.dp).background(ink.copy(alpha=.11f),RoundedCornerShape(8.dp))
        .sizeIn(minWidth=22.dp,minHeight=22.dp).clearAndSetSemantics {contentDescription=listOf(workLabel(layer),workStatus(status)).filter(String::isNotEmpty).joinToString(" · ")},
        contentAlignment=Alignment.Center){
        Text(gitLetter(status),color=ink,fontFamily=FontFamily.Monospace,style=workspaceMeta(),fontWeight=FontWeight.SemiBold)
    }
}

internal class WorkspaceListMotion(val progress:FloatState){
    val previewBounds=mutableMapOf<String,Rect>()
    var origins by mutableStateOf(emptyMap<String,Rect>())
    val destinations=mutableStateMapOf<String,Rect>()
    var mode by mutableStateOf<String?>(null)
        private set
    val active get()=mode!=null
    var dismissSheet:(()->Unit)?=null
    var directoryIndex by mutableStateOf<ProjectRows?>(null)
        private set
    var seed by mutableStateOf<GitWorkingTree?>(null)
    fun start(page:String,tree:GitWorkingTree?,index:ProjectRows?){
        seed=tree.takeIf {page=="Git"};directoryIndex=index
        origins=previewBounds.filter {it.key.startsWith("$page/") && it.value.height>=14f};destinations.clear();mode=page
    }
    fun finish(){mode=null;origins=emptyMap();destinations.clear();directoryIndex=null}
}
internal val LocalWorkspaceListMotion=compositionLocalOf<WorkspaceListMotion?> {null}

@Composable internal fun incomingPanelAction():Modifier{
    val motion=LocalWorkspaceListMotion.current ?: return Modifier
    return Modifier.graphicsLayer {
        if(motion.active){
            val p=((motion.progress.floatValue-.32f)/.68f).coerceIn(0f,1f)
            alpha=p;translationY=(1f-p)*20.dp.toPx()
        }
    }
}

@Composable private fun ChangeLabel(change:GitChange,layer:String?,modifier:Modifier=Modifier){
    val index=change.index.takeUnless {layer=="工作区"}
    val work=change.worktree.takeUnless {layer=="暂存区"}
    Row(modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        WorkspaceFileIcon(change.path,false)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(end=6.dp)){
            val old=if(layer=="暂存区")change.indexFrom else change.worktreeFrom ?: change.indexFrom
            val secondary=MaterialTheme.colorScheme.onSurfaceVariant
            val path=remember(change.path,secondary){
                buildAnnotatedString {
                    append(change.path)
                    val prefix=change.path.lastIndexOf('/')+1
                    if(prefix>0)addStyle(SpanStyle(color=secondary,fontWeight=FontWeight.Normal),0,prefix)
                }
            }
            val summary=old?.let {uiString(R.string.work_from, it)} ?: listOfNotNull(
                index?.let {uiString(R.string.work_index, workStatus(it))},work?.let {uiString(R.string.work_working_tree, workStatus(it))}
            ).joinToString("  ")
            Text(path,color=MaterialTheme.colorScheme.onSurface,style=workspaceBody(),
                maxLines=1,overflow=TextOverflow.MiddleEllipsis)
            Text(summary,style=workspaceMeta(),color=secondary,maxLines=1,overflow=TextOverflow.MiddleEllipsis)
        }
        if(index!=null)GitStatusMark(index,"暂存区")
        if(work!=null)GitStatusMark(work,"工作区")
    }
}

@Composable internal fun MovingChangeLabel(change:GitChange,layer:String?,modifier:Modifier=Modifier){
    val motion=LocalWorkspaceListMotion.current
    val source=layer==null
    val matches=source || layer==(if(change.worktree!=null)"工作区" else "暂存区")
    if(motion==null || !matches){ChangeLabel(change,layer,modifier.then(incomingPanelAction()));return}
    ChangeLabel(change,layer,trackedRowBounds(motion,"Git/"+change.path,source,modifier))
}

@Composable private fun trackedRowBounds(motion:WorkspaceListMotion,path:String,source:Boolean,modifier:Modifier):Modifier{
    DisposableEffect(motion,path,source){onDispose {
        if(source)motion.previewBounds.remove(path) else motion.destinations.remove(path)
    }}
    return modifier.onGloballyPositioned {layout->
        if(source || motion.active){
            val rect=layout.boundsInRoot()
            if(rect.width>0 && rect.height>0){
                if(source)motion.previewBounds[path]=rect else if(motion.destinations[path]!=rect)motion.destinations[path]=rect
            }else if(source)motion.previewBounds.remove(path)
        }
    }.graphicsLayer {
        if(motion.active){
            val matched=path in motion.origins && path in motion.destinations
            val progress=motion.progress.floatValue
            alpha=if(matched)0f else if(source)1f-progress else progress
            if(!matched)translationY=if(source)-12.dp.toPx()*progress else (1f-progress)*20.dp.toPx()
        }
    }
}

@Composable private fun FileLabel(path:String,folder:Boolean,showPath:Boolean,modifier:Modifier=Modifier,expanded:Float=1f){
    Row(modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        WorkspaceFileIcon(path,folder,Modifier.size((28f+6f*expanded).dp))
        Column(Modifier.weight(1f)){
            Text(path.substringAfterLast('/'),color=MaterialTheme.colorScheme.onSurface,style=workspaceBody(),
                maxLines=1,overflow=TextOverflow.MiddleEllipsis)
            if(showPath && '/' in path)Text(path.substringBeforeLast('/'),style=workspaceMeta(),
                color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.MiddleEllipsis)
        }
    }
}

@Composable internal fun MovingFileLabel(path:String,folder:Boolean,source:Boolean,modifier:Modifier=Modifier,showPath:Boolean=false){
    val motion=LocalWorkspaceListMotion.current
    val bounds=if(motion==null)modifier else trackedRowBounds(motion,"文件/$path",source,modifier)
    FileLabel(path,folder,showPath,bounds,expanded=if(source)0f else 1f)
}

// Only visible, matched rows are drawn above the moving sheet and list clips.
@Composable internal fun MovingWorkspaceLabels(motion:WorkspaceListMotion){
    if(!motion.active)return
    val density=LocalDensity.current
    val changes=remember(motion.seed){motion.seed?.changes.orEmpty().associateBy {it.path}}
    for((id,start) in motion.origins){
        val end=motion.destinations[id] ?: continue
        val path=id.substringAfter('/')
        key(path){
            // Fix the label width once. Only layer properties change during a drag.
            // Clipped edge rows fade normally rather than flying in from a false origin.
            val h=(end.height-start.height)*.5f
            Box(Modifier.width(with(density){end.width.toDp()}).graphicsLayer {
                val p=motion.progress.floatValue
                translationX=start.left+(end.left-start.left)*p
                translationY=start.top+(end.top-start.top)*p-h*(1f-p)
                scaleX=1f-.04f*(1f-p)
                scaleY=scaleX
                transformOrigin=androidx.compose.ui.graphics.TransformOrigin(0f,.5f)
            }.clearAndSetSemantics {}){
                if(motion.mode=="文件")FileLabel(path,motion.directoryIndex?.folders?.contains(path)==true,false)
                else changes[path]?.let {change->
                    val target by remember(motion){derivedStateOf {motion.progress.floatValue>=.55f}}
                    ChangeLabel(change,if(!target)null else if(change.worktree!=null)"工作区" else "暂存区")
                }
            }
        }
    }
}
