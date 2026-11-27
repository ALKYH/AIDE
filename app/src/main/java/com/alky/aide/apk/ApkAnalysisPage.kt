package com.alky.aide

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.util.zip.ZipFile
import androidx.core.content.edit

@Composable
internal fun ApkAnalysisPage(ws:Workspace,title:String,foreground:Boolean,
    workspaceView:(WorkspaceView)->Unit,settings:()->Unit){
    val prefs=ws.preferences
    var editWorkspace by rememberSaveable { mutableStateOf(prefs.getString("rebuildState","") in setOf("building","decoding","ready","installing")) }
    val views=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    PanelSwap(editWorkspace,Modifier.fillMaxSize(),direction={_,to->if(to)1 else -1}){editing->
        val active=LocalPanelActive.current
        views.SaveableStateProvider(editing){
            if(editing)ApkEditPage(ws,foreground && active,{if(active)workspaceView(it)},settings){editWorkspace=false}
            else ApkBrowser(ws,title,{if(active)workspaceView(it)},settings){editWorkspace=true}
        }
    }
}

@Composable private fun ApkBrowser(ws:Workspace,title:String,workspaceView:(WorkspaceView)->Unit,
    settings:()->Unit,edit:()->Unit){
    val prefs=ws.preferences
    val state by pref(prefs,"analysisState","new")
    val message by pref(prefs,"analysisMessage","")
    val scope=rememberCoroutineScope()
    var preparing by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf("")}
    var tab by rememberSaveable {mutableStateOf("包信息")}
    val smali=tab=="Smali"
    val raw=tab=="包内文件"
    val kind by pref(prefs,"analysisKind","java")
    var path by rememberSaveable {mutableStateOf("")}
    var query by rememberSaveable {mutableStateOf("")}
    var files by remember {mutableStateOf(emptyList<String>())}
    var lines by remember {mutableStateOf(emptyList<String>())}
    var report by remember {mutableStateOf("")}
    var exporting by remember {mutableStateOf(false)}
    var exportSmali by rememberSaveable {mutableStateOf(false)}
    var exportMessage by remember {mutableStateOf("")}
    val context=ws.context
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        if(uri!=null)scope.launch {
            exporting=true;exportMessage=""
            try{
                withContext(Dispatchers.IO){
                    ws.analysisResult(exportSmali).inputStream().use {src->
                        requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use {dst->src.copyTo(dst)}
                    }
                }
                exportMessage="ZIP 已导出"
            }catch(e:Exception){error=e.localizedMessage.orEmpty()}finally{exporting=false}
        }
    }
    fun submit(){
        if(preparing)return
        preparing=true;error=""
        scope.launch {
            try{withContext(Dispatchers.IO){ws.startAnalysis(smali)}}
            catch(e:Exception){error=e.localizedMessage.orEmpty()}
            finally{preparing=false}
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        if(ok)submit() else error="运行 JADX 需要 Termux 命令权限。包信息仍可查看。"
    }
    fun run(){
        val installed=try{context.packageManager.getPackageInfo("com.termux",0);true}catch(_:PackageManager.NameNotFoundException){false}
        if(!installed){error="运行分析需要 Termux，可在设置的开发环境中安装";return}
        if(context.checkSelfPermission(termuxPermission)==PackageManager.PERMISSION_GRANTED)submit() else permission.launch(termuxPermission)
    }
    LaunchedEffect(ws){
        report=withContext(Dispatchers.IO){ws.analysisReport()}
        if(state=="new")run()
    }
    LaunchedEffect(state,tab){
        files=withContext(Dispatchers.IO){runCatching {
            if(raw)ws.archiveEntries() else if(!ws.analysisResult(smali).isFile)emptyList() else ZipFile(ws.analysisResult(smali)).use {zip->
                zip.entries().asSequence().filter {!it.isDirectory && it.name.startsWith("part-")}.map {it.name}.sorted().toList()
            }
        }.getOrDefault(emptyList())}
    }
    LaunchedEffect(state){
        if(state=="running"){
            val remaining=prefs.getLong("analysisStart",0)+16*60_000L-System.currentTimeMillis()
            delay(remaining.coerceAtLeast(0))
            if(prefs.getString("analysisState","")=="running")prefs.edit {putString("analysisState","failed");putString("analysisMessage","等待 Termux 超时，请检查环境并重试")}
        }
    }
    LaunchedEffect(path,state){
        lines=emptyList()
        if(path.isNotBlank())lines=withContext(Dispatchers.IO){
            if(path in setOf("/jadx.log","/baksmali.log"))return@withContext ws.analysisLog(path=="/baksmali.log").takeIf {it.isFile}?.readLines().orEmpty().ifEmpty {listOf("没有诊断日志")}
            if(raw)return@withContext runCatching {ws.archivePreview(path)}.getOrElse {listOf(it.message.orEmpty())}
            runCatching {ZipFile(ws.analysisResult(smali)).use {zip->
                val entry=requireNotNull(zip.getEntry(path));require(entry.size in 0..2_097_152){"文件超过 2 MiB 预览上限"}
                val bytes=ByteArray(entry.size.toInt())
                java.io.DataInputStream(zip.getInputStream(entry)).use {it.readFully(bytes);require(it.read()==-1){"文件长度不匹配"}}
                bytes.toString(Charsets.UTF_8).lineSequence().take(30001).map {it.take(8000)}.toList().let {
                    if(it.size>30000)it.take(30000)+"… 已显示前 30000 行" else it
                }
            }}.getOrElse {listOf(it.message.orEmpty())}
        }
    }
    val backProgress=rememberBackPreview(path.isNotEmpty()){path=""}
    SideEffect { workspaceView(WorkspaceView("APK · "+tab,path,excerpt=if(path.isBlank())"" else lines.take(45).joinToString("\n").take(3200))) }
    Surface(Modifier.fillMaxSize().backPreview(backProgress)){
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal=WorkbenchGutter,vertical=WorkbenchGap),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                if(path.isNotEmpty())ActionIcon("back","返回文件列表"){path=""}
                Text(if(path.isEmpty())"APK 工作区" else path.substringAfterLast('/'),Modifier.weight(1f),maxLines=1,
                    overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleLarge)
                val analysisJob by pref(prefs,"analysisJob","")
                if(analysisJob.isNotBlank() && tab!="包内文件"){
                    val running=state=="running"
                    val task=if(kind=="smali")"baksmali" else "JADX"
                    TerminalAction(TerminalSource(task,if(running)"$task 正在分析" else message,analysisJob,running){
                        if(running)java.io.File(ws.transferDir(analysisJob),"jadx.log") else ws.analysisLog(kind=="smali")
                    })
                }
            }
            if(path.isNotEmpty()){
                Text(path,maxLines=2,style=MaterialTheme.typography.labelSmall)
                SelectionContainer {LazyColumn {items(lines.size){i->Text(lines[i].ifEmpty {" "},fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)}}}
            }else{
                OptionRail(listOf(RailOption("包信息","info"),RailOption("反编译文件","code"),RailOption("Smali","term"),RailOption("包内文件","files")),tab){if(tab!=it){query="";exportMessage=""};tab=it}
                if(preparing || state=="running"){LinearProgressIndicator(Modifier.fillMaxWidth());Text(if(preparing)"正在准备工具链" else if(kind=="smali")"baksmali 正在读取 DEX" else "JADX 正在分析 APK")}
                val feedback=when(tab){
                    "反编译文件"->prefs.getString("javaResultMessage",if(kind=="java")message else "").orEmpty()
                    "Smali"->prefs.getString("smaliResultMessage",if(kind=="smali")message else "").orEmpty()
                    "包内文件"->""
                    else->message
                }
                if(feedback.isNotBlank() && state!="running")Text(feedback,maxLines=5,style=MaterialTheme.typography.bodySmall)
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
                if(error.contains("Termux"))WorkbenchButton(settings){Text("前往环境设置")}
                if(tab=="包信息"){
                    WorkbenchButton(edit,emphasis=WorkbenchEmphasis.Secondary){Text("编辑与回编译")}
                    if(!preparing && state!="running")Row{
                        WorkbenchButton({run()}){Text(if(files.isEmpty())"生成反编译文件" else "重新分析")}
                        if(state in listOf("partial","failed"))WorkbenchButton({path=if(kind=="smali")"/baksmali.log" else "/jadx.log"}){Text("分析日志")}
                    }
                    SelectionContainer {Text(report,Modifier.verticalScroll(rememberScrollState()),style=MaterialTheme.typography.bodySmall)}
                }else{
                    if(smali && files.isEmpty() && !preparing && state!="running")WorkbenchButton({run()},emphasis=WorkbenchEmphasis.Primary){Text("生成 Smali")}
                    if(!raw && feedback.contains("部分条目"))WorkbenchButton({path=if(smali)"/baksmali.log" else "/jadx.log"}){Text("分析日志")}
                    Field(query,{query=it},"搜索类名或资源路径")
                    val shown=remember(files,query){files.filter {it.contains(query,true)}}
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("${shown.size} 个文件",Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                        if(exportMessage.isNotBlank())Text(exportMessage,style=MaterialTheme.typography.labelSmall)
                        if(!raw && files.isNotEmpty())WorkbenchButton({
                            exportSmali=smali
                            val suffix=if(smali)"smali" else "jadx"
                            export.launch(title.substringBefore(" · APK").replace('/','_')+"-$suffix.zip")
                        },enabled=!exporting && !preparing && state!="running"){Text("导出 ZIP")}
                    }
                    LazyColumn {items(shown,key={it}){name->
                        ListItem(headlineContent={Text(name.substringAfterLast('/'))},
                            supportingContent={Text(name.substringBeforeLast('/'),maxLines=2,overflow=TextOverflow.Ellipsis)},
                            modifier=Modifier.clickable {path=name})
                    }}
                }
            }
        }
    }
}
