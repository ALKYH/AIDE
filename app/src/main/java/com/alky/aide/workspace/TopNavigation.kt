package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.BasicComponent

internal val ProjectBarHeight=52.dp
internal enum class HeaderPanel { Projects, History }

@Composable internal fun ProjectBar(title:String,tab:Int,expanded:Boolean,overlay:Boolean,enabled:Boolean,attribute:String,
    changeMode:(Boolean)->Unit,project:()->Unit,
    leading:@Composable RowScope.(Int,Boolean)->Unit,trailing:@Composable RowScope.(Int)->Unit){
    val motion=checkNotNull(LocalWorkspaceMotion.current)
    val gutter by animateDpAsState(when(tab){0->chatGutter();1->WorkbenchGutter;else->16.dp},
        panelSpring(),label="顶栏页边距")
    BoxWithConstraints(Modifier.fillMaxWidth().height(ProjectBarHeight).padding(start=gutter-6.5.dp,end=gutter)){
        val showMark=maxWidth>=322.dp
        val rail=when{
            maxWidth<332.dp->92.dp
            maxWidth<400.dp->98.dp
            else->106.dp
        }
        val spacious=maxWidth>=358.dp && !overlay
        val outputWidth=with(LocalDensity.current){maxOf(80.dp,16.sp.toDp()*2+34.dp)}
        val left=when(tab){
            0->if(maxWidth<320.dp)65.dp else 80.dp
            1->if(attribute=="全局")172.dp else if(spacious)96.dp else 48.dp
            2->outputWidth
            else->0.dp
        }
        val right=rail+if(tab in 0..1)48.dp else 0.dp
        val available=(maxWidth-right-(if(attribute=="全局")0.dp else 66.dp)).coerceAtLeast(0.dp)
        val start by animateDpAsState(minOf(left,available),panelSpring(),label="工作区操作区")
        val end by animateDpAsState(right,panelSpring(),label="工作区选择区")
        val crossing=motion.active && motion.fromDevice!=motion.toDevice
        val swapping=motion.active && (motion.fromTab!=motion.toTab || crossing && tab==1)
        val controls=if(!swapping)Modifier else Modifier.graphicsLayer {
            val f=motion.fraction.value
            val reveal=if(motion.arrived)f.part(.30f,.77f).ease() else 1f-f.part(.02f,.30f).ease()
            alpha=reveal
            translationY=(1f-reveal)*(if(motion.arrived)9.dp.toPx() else -9.dp.toPx())
            scaleX=.85f+.15f*reveal;scaleY=scaleX
        }
        PanelSwap(tab,Modifier.align(Alignment.CenterStart).width(start).fillMaxHeight().then(controls),fixedSize=true){shown->
            Row(Modifier.fillMaxSize().padding(start=if(shown==0)6.5.dp else 0.dp),
                verticalAlignment=Alignment.CenterVertically){leading(shown,spacious)}
        }
        // Center the title within the bar, clamping to the free space on
        // narrow screens. The navigation hit targets never overlap the switch.
        // The project affordance folds into the rail. Global chat has
        // no pinned project, no invisible hit target and no menu under it.
        if(attribute!="全局" || crossing)androidx.compose.ui.layout.Layout(content={
            val collapse=if(!crossing)Modifier else Modifier.graphicsLayer {
                val phase=motion.global.value
                val uncover=1f-phase.part(.04f,.88f).ease()
                alpha=uncover
                scaleX=.4f+.6f*uncover
                scaleY=.67f+.33f*uncover
                translationY=-5.dp.toPx()*(1f-uncover)
                transformOrigin=androidx.compose.ui.graphics.TransformOrigin(.92f,.5f)
            }
            WorkbenchButton(project,modifier=collapse.semantics {
                contentDescription="切换项目";stateDescription=title+"，"+attribute
            },enabled=enabled){
                if(showMark){
                    WorkspaceMark(attribute,motion)
                    Spacer(Modifier.width(4.dp))
                }
                Box(Modifier.weight(1f,fill=false).clipToBounds(),contentAlignment=Alignment.Center){
                    if(crossing){
                        Text(if(motion.fromDevice)motion.nextTitle else motion.oldTitle,style=MaterialTheme.typography.labelLarge,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                    }else if(motion.active){
                        val sign=motion.direction
                        val textStyle=MaterialTheme.typography.labelLarge
                        @Composable fun Name(value:String,enter:Boolean){
                            Text(value,Modifier.clearAndSetSemantics {}.graphicsLayer {
                                val t=motion.fraction.value.part(.08f,.78f).ease()
                                val show=if(enter)t else 1-t
                                alpha=show
                                translationY=sign*(if(enter)1f else -1f)*(1f-show)*size.height*.88f
                                scaleX=.87f+.13f*show;scaleY=scaleX
                            },style=textStyle,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        Name(motion.oldTitle,false)
                        Name(motion.nextTitle,true)
                    }else Text(title,style=MaterialTheme.typography.labelLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                val rotation=animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="项目菜单箭头")
                Box(Modifier.graphicsLayer {rotationZ=rotation.value}){Glyph("down",15)}
            }
        },modifier=Modifier.fillMaxSize()){measurables,constraints->
            val min=if(crossing && tab==1)(if(spacious)96.dp else 48.dp).roundToPx() else start.roundToPx()
            val edge=constraints.maxWidth-end.roundToPx()
            val button=measurables.single().measure(constraints.copy(minWidth=0,minHeight=0,
                maxWidth=(edge-min).coerceIn(0,320.dp.roundToPx())))
            layout(constraints.maxWidth,constraints.maxHeight){
                val x=((constraints.maxWidth-button.width)/2).coerceIn(min,maxOf(min,edge-button.width))
                val travel=if(crossing)motion.global.value.part(0f,.92f).ease() else 0f
                val shift=(edge-button.width-x+20.dp.toPx())*travel
                button.placeRelative(x+shift.toInt(),(constraints.maxHeight-button.height)/2)
            }
        }
        PanelSwap(tab,Modifier.align(Alignment.CenterEnd).padding(end=rail).width(48.dp).fillMaxHeight().then(controls),
            fixedSize=true){shown->
            Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.End,
                verticalAlignment=Alignment.CenterVertically){trailing(shown)}
        }
        WorkspaceModeControl(attribute=="全局",enabled,changeMode,Modifier.align(Alignment.CenterEnd).width(rail))
    }
}

@Composable internal fun HeaderDropdown(panel:HeaderPanel?,dismiss:()->Unit,projects:@Composable ()->Unit,history:@Composable ()->Unit){
    var last by remember {mutableStateOf<HeaderPanel?>(null)}
    SideEffect {if(panel!=null)last=panel}
    val back=rememberBackPreview(panel!=null){dismiss()}
    val anchor=WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()+ProjectBarHeight
    BoxWithConstraints(Modifier.fillMaxSize().padding(top=anchor).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).clipToBounds()){
        val density=LocalDensity.current
        var dragging by remember(panel){mutableStateOf(false)}
        var distance by remember(panel){mutableFloatStateOf(0f)}
        val pull by animateFloatAsState(if(dragging)distance else 0f,if(dragging)snap() else panelSpring(),label="下拉面板回弹")
        val height=minOf(maxHeight,if(maxHeight<380.dp)maxHeight*.77f else maxHeight*.52f)
        AnimatedVisibility(panel!=null,enter=fadeIn(panelSpring()),exit=fadeOut(panelDismiss())){
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha=.26f)).clickable(
                interactionSource=remember {MutableInteractionSource()},indication=null,onClick=dismiss).semantics {contentDescription="收起下拉面板"})
        }
        AnimatedVisibility(panel!=null,modifier=Modifier.align(Alignment.TopCenter),
            enter=slideInVertically(panelSpring()){-it}+fadeIn(panelSpring()),
            exit=slideOutVertically(panelDismiss()){-it}+fadeOut(panelDismiss())){
            val shown=panel ?: last
            FloatingPanel(Modifier.widthIn(max=600.dp).fillMaxWidth().height(height).graphicsLayer {
                translationY=pull-size.height*kotlin.math.abs(back.floatValue)
            },shape=RoundedCornerShape(bottomStart=26.dp,bottomEnd=26.dp)){
                Column(Modifier.fillMaxSize()){
                    Box(Modifier.weight(1f)){PanelSwap(shown,Modifier.fillMaxSize()){page->
                        when(page){HeaderPanel.Projects->projects();HeaderPanel.History->history();null->Unit}
                    }}
                    PanelHandle("收起下拉列表",Modifier.draggable(rememberDraggableState {dy->
                        distance=(distance+dy).coerceIn(-with(density){height.toPx()},0f)
                    },Orientation.Vertical,onDragStarted={distance=0f;dragging=true},onDragStopped={speed->
                        if(distance < -with(density){36.dp.toPx()} || speed < -650f)dismiss()
                        dragging=false
                    }),dismiss)
                }
            }
        }
    }
}

internal suspend fun recordOpenedProject(context:Context,store:SharedPreferences,active:String)=withContext(Dispatchers.IO){
    val edit=store.edit()
    if(!store.getBoolean("recentProjectsInitialised",false)){
        val ids=store.all.keys.filter {it.startsWith("label.")}.map {it.removePrefix("label.")}+"default"
        for(id in ids){
            if(id==active || store.contains("opened.$id"))continue
            val file=runCatching {File(context.applicationInfo.dataDir,"shared_prefs/"+projectPrefs(id)+".xml")}.getOrNull()
            val time=file?.lastModified() ?: 0L
            if(time>0)edit.putLong("opened.$id",time)
        }
        edit.putBoolean("recentProjectsInitialised",true)
    }
    edit.putLong("opened.$active",System.currentTimeMillis()).apply()
}

@Composable internal fun RecentProjects(store:SharedPreferences,active:String,select:(String)->Unit,manage:(String)->Unit){
    val recent=remember(store,active){
        val labels=store.all
        (labels.keys.filter {it.startsWith("opened.")}.map {it.removePrefix("opened.")}+active).distinct()
            .filter {it=="default" || labels.containsKey("label.$it")}
            .sortedWith(compareByDescending<String>{it==active}.thenByDescending {store.getLong("opened.$it",0)})
            .take(10)
    }
    LazyColumn(Modifier.fillMaxSize()){
        item {WorkspacePanelHeader("我的项目",null){
            ActionIcon("plus","新建项目"){manage("新建项目")}
            WorkbenchButton({manage("项目")}){Text("全部项目")}
        }}
        item {Text("最近打开",Modifier.padding(horizontal=16.dp,vertical=6.dp),style=MaterialTheme.typography.labelMedium)}
        items(recent,key={it}){id->
            BasicComponent(title=store.getString("label.$id","我的项目"),summary=store.getString("meta.$id",null),onClick={select(id)},
                startAction={Box(Modifier.padding(end=10.dp)){Glyph(if(store.getBoolean("device.$id",false))"graph" else "files",19)}},endActions={if(active==id)Glyph("check",18)})
        }
    }
}
