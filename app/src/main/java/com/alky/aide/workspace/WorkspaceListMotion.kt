package com.alky.aide

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal fun gitLetter(status:String)=when(status){
    "未跟踪"->"U";"新增"->"A";"修改"->"M";"删除"->"D";"重命名"->"R";"复制"->"C"
    "冲突"->"!";"已忽略"->"I";"已跟踪"->"=";else->"?"
}

@Composable internal fun GitStatusMark(status:String,layer:String=""){
    val colors=MaterialTheme.colorScheme
    val ink=when(status){"删除","冲突"->colors.error;"已跟踪","已忽略"->colors.onSurfaceVariant;else->colors.primary}
    Box(Modifier.padding(horizontal=2.dp).background(ink.copy(alpha=.12f),RoundedCornerShape(5.dp))
        .sizeIn(minWidth=23.dp,minHeight=22.dp).clearAndSetSemantics {contentDescription=listOf(layer,status).filter(String::isNotEmpty).joinToString(" · ")},
        contentAlignment=Alignment.Center){
        Text(gitLetter(status),color=ink,fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.labelMedium)
    }
}

internal class WorkspaceListMotion(val progress:FloatState){
    val previewBounds=mutableMapOf<String,Rect>()
    var origins by mutableStateOf(emptyMap<String,Rect>())
    val destinations=mutableStateMapOf<String,Rect>()
    var mode by mutableStateOf<String?>(null)
        private set
    val active get()=mode!=null
    var directoryIndex by mutableStateOf<DirectoryIndex?>(null)
        private set
    var seed by mutableStateOf<GitWorkingTree?>(null)
    fun start(page:String,tree:GitWorkingTree?,index:DirectoryIndex?){
        seed=tree;directoryIndex=index
        origins=previewBounds.filterKeys {it.startsWith("$page/")};destinations.clear();mode=page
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
        Glyph("file",18,tint=MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)){
            Text(change.path,color=MaterialTheme.colorScheme.onSurface,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium)
            val old=if(layer=="暂存区")change.indexFrom else change.worktreeFrom ?: change.indexFrom
            val summary=old?.let {"原路径 · $it"} ?: listOfNotNull(index?.let {"暂存区 · $it"},work?.let {"工作区 · $it"}).joinToString("　")
            Text(summary,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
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

@Composable private fun FileLabel(path:String,folder:Boolean,showPath:Boolean,modifier:Modifier=Modifier){
    Row(modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
        Glyph(if(folder)"files" else "file",17,tint=MaterialTheme.colorScheme.onSurface)
        Text(if(showPath)path else path.substringAfterLast('/'),Modifier.weight(1f),color=MaterialTheme.colorScheme.onSurface,style=MaterialTheme.typography.bodyMedium,
            maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}

@Composable internal fun MovingFileLabel(path:String,folder:Boolean,source:Boolean,modifier:Modifier=Modifier,showPath:Boolean=false){
    val motion=LocalWorkspaceListMotion.current
    val bounds=if(motion==null)modifier else trackedRowBounds(motion,"文件/$path",source,modifier)
    FileLabel(path,folder,showPath,bounds)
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
            val p=motion.progress.floatValue
            val x=start.left+(end.left-start.left)*p
            val y=start.top+(end.top-start.top)*p
            val width=start.width+(end.width-start.width)*p
            Box(Modifier.offset {IntOffset(x.roundToInt(),y.roundToInt())}.width(with(density){width.toDp()}).clearAndSetSemantics {}){
                if(motion.mode=="文件")FileLabel(path,motion.directoryIndex?.folders?.contains(path)==true,false)
                else changes[path]?.let {change->ChangeLabel(change,if(p<.55f)null else if(change.worktree!=null)"工作区" else "暂存区")}
            }
        }
    }
}
