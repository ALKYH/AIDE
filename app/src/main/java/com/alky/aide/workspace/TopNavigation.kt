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

@Composable internal fun ProjectBar(title:String,tab:Int,expanded:Boolean,overlay:Boolean,enabled:Boolean,project:()->Unit,
    leading:@Composable RowScope.(Int,Boolean)->Unit,trailing:@Composable RowScope.(Int)->Unit,terminal:@Composable ()->Unit){
    // Match the wordmark and the visible 35 dp terminal tile to the body.
    // Keep the full 48 dp hit target and the project selector centered.
    val gutter by animateDpAsState(when(tab){0->chatGutter();1->WorkbenchGutter;else->16.dp},
        panelSpring(),label="顶栏页边距")
    BoxWithConstraints(Modifier.fillMaxWidth().height(ProjectBarHeight).padding(horizontal=gutter-6.5.dp)){
        val spacious=maxWidth>=340.dp && !overlay
        // Reserve two scaled characters, the chevron and the button insets.
        val outputWidth=with(LocalDensity.current){maxOf(80.dp,16.sp.toDp()*2+34.dp)}
        val side=when(tab){0,1->96.dp;2->outputWidth;else->48.dp}
        val budget=(maxWidth/2-24.dp).coerceAtLeast(0.dp)
        val clearance by animateDpAsState(minOf(side,budget),panelSpring(),label="顶栏避让")
        PanelSwap(tab,Modifier.align(Alignment.CenterStart).width(clearance).fillMaxHeight(),fixedSize=true){shown->
            Row(Modifier.fillMaxSize().padding(start=if(shown==0)6.5.dp else 0.dp),
                verticalAlignment=Alignment.CenterVertically){leading(shown,spacious)}
        }
        Box(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal=clearance+2.dp),contentAlignment=Alignment.Center){
            WorkbenchButton(project,modifier=Modifier.widthIn(max=320.dp).semantics {contentDescription="切换项目";stateDescription=title},enabled=enabled){
                ChatSwap(title,Modifier.weight(1f,fill=false),Alignment.Center){name->
                    Text(name,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                val rotation=animateFloatAsState(if(expanded)180f else 0f,panelSpring(),label="项目菜单箭头")
                Box(Modifier.graphicsLayer {rotationZ=rotation.value}){Glyph("down",15)}
            }
        }
        PanelSwap(tab,Modifier.align(Alignment.CenterEnd).padding(end=48.dp)
            .width((clearance-48.dp).coerceAtLeast(0.dp)).fillMaxHeight(),fixedSize=true){shown->
            Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.End,
                verticalAlignment=Alignment.CenterVertically){trailing(shown)}
        }
        Box(Modifier.align(Alignment.CenterEnd)){terminal()}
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
                startAction={Box(Modifier.padding(end=10.dp)){Glyph("files",19)}},endActions={if(active==id)Glyph("check",18)})
        }
    }
}
