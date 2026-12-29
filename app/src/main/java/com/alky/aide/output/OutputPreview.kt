package com.alky.aide

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive

internal class OutputState(show:Boolean=false,file:String="",collapsed:Boolean=false,immersive:Boolean=false){
    var workflows by mutableStateOf(!show)
    var dark by mutableStateOf<Boolean?>(null)
    var preview by mutableStateOf(show)
    var selected by mutableStateOf(file)
    var folded by mutableStateOf(collapsed)
    var full by mutableStateOf(immersive)
    fun show(name:String=selected){selected=name;preview=true;workflows=false}
    fun build(){full=false;folded=false;preview=false;workflows=false}
    fun workflows(){build();workflows=true}
}

@Composable internal fun rememberOutputState(project:String)=rememberSaveable(project,saver=listSaver<OutputState,Any>(
    save={listOf(it.preview,it.selected,it.folded,it.full,it.dark?.toString().orEmpty(),it.workflows)},
    restore={OutputState(it[0] as Boolean,it[1] as String,it[2] as Boolean,it[3] as Boolean).apply {dark=(it.getOrNull(4) as? String)?.toBooleanStrictOrNull();workflows=it.getOrNull(5) as? Boolean ?: !preview}}
)){OutputState()}

@Composable internal fun OutputModeButton(state:OutputState,open:()->Unit){
    var menu by remember{mutableStateOf(false)}
    Box {
        val mode=if(state.workflows)"工作流" else if(state.preview)"预览" else "构建"
        WorkbenchButton({open();menu=true},Modifier.semantics {
            contentDescription="切换工作流、构建与预览";stateDescription=mode
        }){
            Text(mode,Modifier.weight(1f,fill=false),maxLines=1)
            Glyph(if(menu)"up" else "down",15)
        }
        WorkbenchMenu(menu,{menu=false},listOf(
            WorkbenchChoice("工作流",selected=state.workflows){state.workflows()},
            WorkbenchChoice("构建",selected=!state.preview && !state.workflows){state.build()},
            WorkbenchChoice("预览",selected=state.preview){state.show()}
        ))
    }
}

internal enum class PreviewKind(val title:String){ HTML("HTML"), Layout("Android XML") }

internal fun previewKind(path:String):PreviewKind? {
    val file=path.substringAfterLast('/')
    return when(file.substringAfterLast('.',"").lowercase()){
        "html","htm" -> PreviewKind.HTML
        "xml" -> {
            val dir=path.substringBeforeLast('/',"")
            val resource=dir.substringAfterLast('/').substringBefore('-')
            if(file in setOf("AndroidManifest.xml","pom.xml","lint.xml") || (dir.substringBeforeLast('/',"").substringAfterLast('/')=="res" && resource!="layout"))null
            else PreviewKind.Layout
        }
        else -> null
    }
}

internal fun choosePreview(files:List<String>,selected:String,current:String):String =
    selected.takeIf {it in files} ?: current.takeIf {it in files} ?: files.firstOrNull {it=="index.html"}
        ?: files.firstOrNull {it.startsWith("res/layout") || it.contains("/res/layout") || it.endsWith("/index.html")} ?: files.firstOrNull().orEmpty()

@Composable private fun PreviewPicker(files:List<String>,selected:String,dismiss:()->Unit,choose:(String)->Unit){
    var filter by remember {mutableStateOf("")}
    val matches=remember(files,filter){files.filter {it.contains(filter.trim(),ignoreCase=true)}}
    WorkspaceDialog(dismiss,"选择预览文件",text={
        Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
            Field(filter,{filter=it},"搜索文件名或路径")
            if(matches.isEmpty())Text("没有匹配的 HTML 或布局 XML")
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=370.dp)){
                items(matches,key={it}){name->
                    val kind=previewKind(name)!!
                    top.yukonga.miuix.kmp.basic.BasicComponent(
                        title=name.substringAfterLast('/'),
                        summary=name.substringBeforeLast('/',kind.title),
                        startAction={Box(Modifier.padding(end=12.dp)){Glyph(if(kind==PreviewKind.HTML)"code" else "device",20)}},
                        endActions={if(selected==name)Glyph("check",18)},
                        onClick={choose(name)})
                }
            }
        }
    },confirmButton={WorkbenchButton(dismiss){Text("关闭")}})
}

@Composable private fun HideSystemBars(activity:Activity){
    val view=LocalView.current
    DisposableEffect(activity,view){
        val bars=WindowInsetsCompat.Type.systemBars()
        val controller=WindowCompat.getInsetsController(activity.window,view)
        val old=controller.systemBarsBehavior
        controller.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(bars)
        onDispose {
            controller.show(bars)
            controller.systemBarsBehavior=old
        }
    }
}

@Composable internal fun PreviewHint(title:String,detail:String,action:String,click:()->Unit){
    Column(Modifier.fillMaxSize().padding(22.dp),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(12.dp,Alignment.CenterVertically)){
        Glyph("device",38,tint=MaterialTheme.colorScheme.primary)
        Text(title,style=MaterialTheme.typography.titleMedium)
        Text(detail,style=MaterialTheme.typography.bodyMedium,maxLines=5,overflow=TextOverflow.Ellipsis)
        WorkbenchButton(click,emphasis=WorkbenchEmphasis.Secondary){Text(action)}
    }
}

@Composable internal fun OutputPreview(ws:Workspace,state:OutputState,current:String,revision:Int,
    backEnabled:Boolean,edit:(String,Boolean)->Unit){
    var refresh by remember {mutableIntStateOf(0)}
    var picker by remember {mutableStateOf(false)}
    var files by remember(ws){mutableStateOf<List<String>?>(null)}
    var scanError by remember(ws){mutableStateOf<String?>(null)}
    LaunchedEffect(ws,revision,refresh){
        scanError=null
        try {
            val names=withContext(Dispatchers.IO){
                val skip=setOf(".gradle",".idea",".cxx","node_modules")
                val explicit=state.selected.ifBlank {current}
                ws.root.walkTopDown().onEnter {dir->
                    ensureActive()
                    dir==ws.root || (dir.isWorkspaceEntry() && (dir.name !in skip ||
                        explicit.startsWith(dir.relativeTo(ws.root).invariantSeparatorsPath+"/")))
                }.filter {it.isFile && it.isWorkspaceEntry()}
                    .map {it.relativeTo(ws.root).invariantSeparatorsPath}
                    .filter {previewKind(it)!=null}.sorted().toList()
            }
            state.selected=choosePreview(names,state.selected,current)
            files=names
        }catch(e:CancellationException){throw e}
        catch(e:Exception){scanError=e.localizedMessage ?: "请检查项目目录权限"}
    }
    val file=state.selected
    val kind=previewKind(file)
    val full=state.full
    val activity=LocalActivity.current
    if(full && activity!=null)HideSystemBars(activity)
    rememberBackPreview(backEnabled && !picker){
        when {
            state.full -> state.full=false
            state.folded -> state.folded=false
            else -> state.build()
        }
    }
    Column(Modifier.fillMaxSize().padding(bottom=LocalDockInset.current)){
        if(!full)Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
            WorkbenchButton({picker=true},Modifier.weight(1f).semantics {
                contentDescription="选择预览文件";stateDescription=file
            },enabled=!files.isNullOrEmpty()){
                Column(Modifier.weight(1f)){
                    Text(file.substringAfterLast('/').ifBlank {"选择预览文件"},maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(kind?.title ?: "HTML / Android XML",style=MaterialTheme.typography.labelSmall,
                        color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)
                }
                Glyph("down",16)
            }
            ActionIcon("refresh","刷新预览"){refresh++}
            ActionIcon(if(state.folded)"dockOpen" else "dockClose",if(state.folded)"展开底栏" else "收起底栏"){
                state.folded=!state.folded
            }
            ActionIcon("expand","全屏预览",kind!=null){state.full=true}
            Box{
                var more by remember {mutableStateOf(false)}
                ActionIcon("more","预览操作",kind!=null){more=true}
                val dark=state.dark ?: androidx.compose.foundation.isSystemInDarkTheme()
                WorkbenchMenu(more,{more=false},buildList {
                    add(WorkbenchChoice("分屏编辑"){edit(file,true)})
                    add(WorkbenchChoice("在工作区编辑"){edit(file,false)})
                    if(kind==PreviewKind.Layout)add(WorkbenchChoice(if(dark)"切换浅色主题" else "切换深色主题"){state.dark=!dark})
                },alignEnd=true)
            }
        }
        val frame=if(full)Modifier else Modifier.padding(horizontal=12.dp,vertical=6.dp).clip(RoundedCornerShape(18.dp))
        Box(Modifier.fillMaxSize().then(frame).background(MaterialTheme.colorScheme.surfaceContainerLow)){
            when {
                scanError!=null -> PreviewHint("无法读取项目",scanError.orEmpty(),"重试"){refresh++}
                files==null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                kind==null -> PreviewHint("还没有可预览的页面","在工作区添加 HTML 文件或 Android 布局 XML，然后刷新。","刷新"){refresh++}
                else -> key(ws,file,revision,refresh){
                    PreviewContent(ws,file,kind,state.dark){edit(file,false)}
                }
            }
            if(full)Surface(Modifier.align(Alignment.TopEnd).padding(10.dp),shape=RoundedCornerShape(24.dp),
                color=MaterialTheme.colorScheme.surface.copy(alpha=.90f),shadowElevation=4.dp){
                ActionIcon("collapse","退出全屏"){state.full=false}
            }
        }
    }
    DialogWhen(picker){PreviewPicker(files.orEmpty(),file,{picker=false}){state.selected=it;picker=false}}
}
