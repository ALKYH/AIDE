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
                exportMessage=uiString(R.string.extra_apkanalysispage_zip)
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
        if(ok)submit() else error=uiString(R.string.extra_apkanalysispage_jadx_grant)
    }
    fun run(){
        val installed=try{context.packageManager.getPackageInfo("com.termux",0);true}catch(_:PackageManager.NameNotFoundException){false}
        if(!installed){error=uiString(R.string.extra_apkanalysispage_jadx_install);return}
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
            if(prefs.getString("analysisState","")=="running")prefs.edit {putString("analysisState","failed");putString("analysisMessage",uiString(R.string.extra_apkanalysispage_timeout))}
        }
    }
    LaunchedEffect(path,state){
        lines=emptyList()
        if(path.isNotBlank())lines=withContext(Dispatchers.IO){
            if(path in setOf("/jadx.log","/baksmali.log"))return@withContext ws.analysisLog(path=="/baksmali.log").takeIf {it.isFile}?.readLines().orEmpty().ifEmpty {listOf(uiString(R.string.extra_apkanalysispage_logs_empty))}
            if(raw)return@withContext runCatching {ws.archivePreview(path)}.getOrElse {listOf(it.message.orEmpty())}
            runCatching {ZipFile(ws.analysisResult(smali)).use {zip->
                val entry=requireNotNull(zip.getEntry(path));require(entry.size in 0..2_097_152){uiString(R.string.extra_apkanalysispage_limit)}
                val bytes=ByteArray(entry.size.toInt())
                java.io.DataInputStream(zip.getInputStream(entry)).use {it.readFully(bytes);require(it.read()==-1){uiString(R.string.extra_apkanalysispage_mismatch)}}
                bytes.toString(Charsets.UTF_8).lineSequence().take(30001).map {it.take(8000)}.toList().let {
                    if(it.size>30000)it.take(30000)+uiString(R.string.extra_apkanalysispage_truncated) else it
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
                if(path.isNotEmpty())ActionIcon("back",uiString(R.string.extra_apkanalysispage_back)){path=""}
                Text(if(path.isEmpty())uiString(R.string.extra_apkanalysispage_workspace) else path.substringAfterLast('/'),Modifier.weight(1f),maxLines=1,
                    overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleLarge)
            }
            if(path.isNotEmpty()){
                Text(path,maxLines=2,style=MaterialTheme.typography.labelSmall)
                SelectionContainer {LazyColumn {items(lines.size){i->Text(lines[i].ifEmpty {" "},fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)}}}
            }else{
                val tabs=listOf(RailOption(uiString(R.string.extra_apkanalysispage_info),"info"),RailOption(uiString(R.string.extra_apkanalysispage_sources),"code"),RailOption("Smali","term"),RailOption(uiString(R.string.extra_apkanalysispage_contents),"files"))
                val ids=listOf("包信息","反编译文件","Smali","包内文件")
                OptionRail(tabs,tabs[ids.indexOf(tab).coerceAtLeast(0)].label){ label ->
                    val id=ids[tabs.indexOfFirst {it.label==label}]
                    if(tab!=id){query="";exportMessage=""}
                    tab=id
                }
                if(preparing || state=="running"){LinearProgressIndicator(Modifier.fillMaxWidth());Text(if(preparing)uiString(R.string.extra_apkanalysispage_preparing) else if(kind=="smali")uiString(R.string.extra_apkanalysispage_dex) else uiString(R.string.extra_apkanalysispage_analyzing))}
                val feedback=when(tab){
                    "反编译文件"->prefs.getString("javaResultMessage",if(kind=="java")message else "").orEmpty()
                    "Smali"->prefs.getString("smaliResultMessage",if(kind=="smali")message else "").orEmpty()
                    "包内文件"->""
                    else->message
                }
                if(feedback.isNotBlank() && state!="running")Text(feedback,maxLines=5,style=MaterialTheme.typography.bodySmall)
                val analysisJob by pref(prefs,"analysisJob","")
                if(analysisJob.isNotBlank() && state=="running" && !raw){
                    TaskLog(uiString(R.string.extra_apkanalysispage_logs),analysisJob,"",true){java.io.File(ws.transferDir(analysisJob),"jadx.log")}
                }
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
                if(error.contains("Termux"))WorkbenchButton(settings){Text(uiString(R.string.extra_apkanalysispage_settings))}
                if(tab=="包信息"){
                    WorkbenchButton(edit,emphasis=WorkbenchEmphasis.Secondary){Text(uiString(R.string.extra_apkanalysispage_edit))}
                    if(!preparing && state!="running")Row{
                        WorkbenchButton({run()}){Text(if(files.isEmpty())uiString(R.string.extra_apkanalysispage_decompile) else uiString(R.string.extra_apkanalysispage_repeat))}
                        if(state in listOf("done","partial","failed"))WorkbenchButton({path=if(kind=="smali")"/baksmali.log" else "/jadx.log"}){Text(uiString(R.string.extra_apkanalysispage_logs))}
                    }
                    SelectionContainer {Text(report,Modifier.verticalScroll(rememberScrollState()),style=MaterialTheme.typography.bodySmall)}
                }else{
                    if(smali && files.isEmpty() && !preparing && state!="running")WorkbenchButton({run()},emphasis=WorkbenchEmphasis.Primary){Text(uiString(R.string.extra_apkanalysispage_smali))}
                    if(!raw && feedback.contains(uiString(R.string.extra_apkanalysispage_partial)))WorkbenchButton({path=if(smali)"/baksmali.log" else "/jadx.log"}){Text(uiString(R.string.extra_apkanalysispage_logs))}
                    Field(query,{query=it},uiString(R.string.extra_apkanalysispage_search))
                    val shown=remember(files,query){files.filter {it.contains(query,true)}}
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(uiString(R.string.extra_apkanalysispage_files, shown.size),Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                        if(exportMessage.isNotBlank())Text(exportMessage,style=MaterialTheme.typography.labelSmall)
                        if(!raw && files.isNotEmpty())WorkbenchButton({
                            exportSmali=smali
                            val suffix=if(smali)"smali" else "jadx"
                            export.launch(title.substringBefore(" · APK").replace('/','_')+"-$suffix.zip")
                        },enabled=!exporting && !preparing && state!="running"){Text(uiString(R.string.extra_apkanalysispage_export))}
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
