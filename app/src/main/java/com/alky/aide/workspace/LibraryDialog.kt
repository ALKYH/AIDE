package com.alky.aide

import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.util.UUID

fun projectPrefs(id:String) = if(id=="default") "studio" else "studio-"+UUID.fromString(id)

@Composable
fun LibraryDialog(prefs:SharedPreferences, active:String, close:()->Unit, initialPage:String="项目", select:(String)->Unit) {
    val projects=remember(prefs){(mapOf("default" to workLabel("我的项目"))+prefs.all.filterKeys {it.startsWith("label.")}
        .mapKeys {it.key.removePrefix("label.")}.mapValues {it.value.toString()}).toList().sortedBy {it.second}}
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var page by rememberSaveable {mutableStateOf(initialPage)}
    var name by rememberSaveable {mutableStateOf("")}
    var template by rememberSaveable {mutableStateOf("通用")}
    var address by rememberSaveable {mutableStateOf("")}
    var branch by rememberSaveable {mutableStateOf("")}
    var filter by rememberSaveable {mutableStateOf("")}
    var system by rememberSaveable {mutableStateOf(false)}
    var apps by remember {mutableStateOf(emptyList<InstalledSource>())}
    var loading by remember {mutableStateOf(false)}
    var busy by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf("")}
    var cloneProgress by remember {mutableStateOf("")}
    val dialog=LocalDialogVisibility.current
    fun openProject(id:String){
        if(dialog==null){select(id);return}
        dialog.afterExit {select(id)}
        close()
    }
    fun open(block:()->String){
        if(busy)return
        busy=true;error="";cloneProgress=""
        scope.launch {
            try{openProject(withContext(Dispatchers.IO){block()})}
            catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_open_project)}
            finally{busy=false}
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)open {importApk(context,uri=uri)}
    }
    LaunchedEffect(page){
        if(page=="已安装应用"){
            loading=true
            try{apps=withContext(Dispatchers.IO){installedSources(context)}}
            catch(e:Exception){error=e.localizedMessage?.let(::workError).orEmpty()}finally{loading=false}
        }
    }
    WorkspaceDialog(onDismissRequest={if(!busy)close()},title=workLabel(page),text={
        PanelSwap(page,direction={_,to->if(to=="项目")-1 else 1}){shown->
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=480.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            when(shown){
                "项目" -> {
                    item { MenuRow("plus",uiString(R.string.work_new_project)){if(!busy){page="新建项目";error=""}} }
                    item { MenuRow("graph",uiString(R.string.work_clone_git_repository)){if(!busy){page="克隆 Git 仓库";error=""}} }
                    item { MenuRow("code",uiString(R.string.work_inspect_installed_app)){if(!busy){page="已安装应用";error=""}} }
                    item { MenuRow("file",uiString(R.string.work_choose_apk)){if(!busy)picker.launch(arrayOf("*/*"))} }
                    item {HorizontalDivider()}
                    items(projects,key={it.first}){(id,title)->WorkbenchButton({openProject(id)},enabled=!busy){
                        Column(Modifier.fillMaxWidth()){
                            Text(if(id==active)uiString(R.string.work_current, title) else title)
                            prefs.getString("meta.$id",null)?.let {Text(projectMetadata(it),style=MaterialTheme.typography.bodySmall)}
                        }
                    }}
                }
                "新建项目" -> {
                    item {Field(name,{name=it.take(60)},uiString(R.string.work_project_name))}
                    item {
                    val choices=listOf("通用",deviceLabel,"Kotlin","网页")
                    val labels=choices.map(::workLabel)
                    SettingsChoice(uiString(R.string.work_project_type),labels,workLabel(template)){template=choices[labels.indexOf(it)]}
                }
                    if(template==deviceLabel)item {SettingsInfo(uiString(R.string.work_global_mode),uiString(R.string.work_track_edits_across_folders_use_to),"files")}
                }
                "克隆 Git 仓库" -> {
                    item {Field(address,{address=it},uiString(R.string.work_https_url_or_owner_repo))}
                    if(address.trim().startsWith("git@"))item {Text(uiString(R.string.work_clones_over_https),style=MaterialTheme.typography.bodySmall)}
                    item {Field(branch,{branch=it},uiString(R.string.work_branch_optional))}
                }
                "已安装应用" -> {
                    item {Field(filter,{filter=it},uiString(R.string.work_search_by_app_or_package))}
                    item {ToggleRow(uiString(R.string.work_show_system_apps),system){system=it}}
                    val shown=apps.filter {(system || !it.system) && (it.name.contains(filter,true)||it.pkg.contains(filter,true))}
                    if(shown.isEmpty())item {Text(if(loading)uiString(R.string.work_loading_apps) else uiString(R.string.work_no_matching_apps))}
                    items(shown,key={it.pkg}){app->
                        WorkbenchButton({open {importApk(context,installed=app.pkg)}},enabled=!busy){
                            Column(Modifier.fillMaxWidth()){Text(app.name);Text(app.pkg,style=MaterialTheme.typography.bodySmall)}
                        }
                    }
                }
            }
        }}
    },confirmButton={
        Column {
            if(error.isNotBlank())Text(error.take(400),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            if(busy){top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth());if(cloneProgress.isNotBlank())Text(cloneProgress,style=MaterialTheme.typography.bodySmall)}
            if(page=="克隆 Git 仓库")WorkbenchButton({
                val url=address.trim();val ref=branch.trim()
                open {val remote=repositoryAddress(url)
                    val token=if(remote.host.equals("github.com",true) && remote.port in listOf(-1,443))GitHubConnection(context).read() else ""
                    cloneRemoteProject(context,url,ref,token,progress={cloneProgress=it})}
            },enabled=!busy && address.isNotBlank(),emphasis=WorkbenchEmphasis.Primary){Text(uiString(R.string.work_clone_and_open))}
            if(page=="新建项目")WorkbenchButton({
                val label=name.trim();val kind=template
                open {if(kind==deviceLabel)createDeviceProject(context,prefs,label) else if(kind=="Kotlin")createKotlinProject(context,label) else UUID.randomUUID().toString().also {id->
                    val general=kind=="通用"
                    val project=context.getSharedPreferences(projectPrefs(id),0)
                    check(project.edit().putString("projectType",if(general)"general" else "web")
                        .putString("scheme.selection",if(general)unboundScheme else "android").commit())
                    prefs.edit().putString("label.$id",label).apply()
                }}
            },enabled=!busy && name.isNotBlank() && projects.none {it.second==name.trim()},emphasis=WorkbenchEmphasis.Primary){Text(uiString(R.string.work_create_project))}
        }
    },dismissButton={WorkbenchButton({if(page=="项目")close() else {page="项目";error=""}},enabled=!busy){Text(if(page=="项目")uiString(R.string.work_close) else uiString(R.string.work_back))}})
}
