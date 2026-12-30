package com.alky.aide

import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.*
import java.net.URL
import javax.net.ssl.HttpsURLConnection

private data class BrowserPage(val repository:String,val folder:String,val file:String,val preview:String,val entries:List<GitEntry>){
    val depth get()=(if(repository.isEmpty())0 else 1)+(if(folder.isEmpty())0 else 1+folder.count {it=='/'})+(if(file.isEmpty())0 else 1)
}

private data class GitEntry(val name:String,val path:String,val type:String)

private class GitRateLimit:Exception("GitHub 请求受限，请稍后重试或使用有读取权限的令牌")

private class PublicSnapshot(val slug:String,val files:Map<String,ByteArray>) {
    fun children(dir:String):List<GitEntry>{
        val prefix=if(dir.isEmpty()) "" else "$dir/"
        return files.keys.filter {it.startsWith(prefix)}.map { full ->
            val rest=full.removePrefix(prefix)
            val name=rest.substringBefore('/')
            GitEntry(name,prefix+name,if('/' in rest)"dir" else "file")
        }.distinctBy {it.path}
    }
}

private fun snapshot(slug:String):PublicSnapshot {
    val conn=URL("https://codeload.github.com/$slug/zip/HEAD").openConnection() as HttpsURLConnection
    conn.connectTimeout=12000
    conn.readTimeout=30000
    try {
        check(conn.responseCode==200){"无法读取公开仓库，请检查网络或连接 GitHub 账号"}
        val files=mutableMapOf<String,ByteArray>()
        var total=0
        java.util.zip.ZipInputStream(conn.inputStream.buffered()).use { zip ->
            while(true) {
                val item=zip.nextEntry ?: break
                val path=item.name.substringAfter('/',"")
                if(item.isDirectory || path.isEmpty())continue
                require(files.size<4096){"仓库较大，请连接 GitHub 账号后浏览"}
                val out=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(8192)
                var length=0
                while(true){
                    val n=zip.read(buffer)
                    if(n<0)break
                    length+=n
                    total+=n
                    require(total<=16*1024*1024){"仓库较大，请连接 GitHub 账号后浏览"}
                    if(length<=512*1024)out.write(buffer,0,n)
                }
                if(length<=512*1024)files[path]=out.toByteArray()
            }
        }
        return PublicSnapshot(slug,files)
    }finally{conn.disconnect()}
}
private fun api(path:String,token:String):String {
    val conn=URL("https://api.github.com/"+path).openConnection() as HttpsURLConnection
    try {
        conn.instanceFollowRedirects=false
        conn.connectTimeout=15000
        conn.readTimeout=30000
        conn.setRequestProperty("User-Agent","AIDE-Android")
        conn.setRequestProperty("Accept","application/vnd.github+json")
        if(token.isNotBlank()) conn.setRequestProperty("Authorization","Bearer "+token.trim())
        val code=conn.responseCode
        if(code==403 || code==429)throw GitRateLimit()
        require(code==200) {when(code){
            401 -> "GitHub 令牌无效或已过期"
            403,429 -> "GitHub 限流或权限不足，可使用有仓库读取权限的令牌重试"
            404 -> "找不到仓库或文件，请检查地址和访问权限"
            else -> "GitHub 请求失败（HTTP $code）"
        }}
        return conn.inputStream.bufferedReader().use{it.readText()}
    }finally{conn.disconnect()}
}

private fun repoName(input:String):String {
    val slug=input.trim().removePrefix("https://github.com/").trimEnd('/').removeSuffix(".git")
    require(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+").matches(slug) && slug.substringAfter('/') !in listOf(".","..")){"请输入 GitHub 仓库链接或 owner/repo"}
    return slug
}

@Composable
fun GitHubPanel(ws:Workspace, directory:String, incoming:String?, consumed:()->Unit, openProject:(String)->Unit, updated:()->Unit, openFile:(String)->Unit) {
    var address by rememberSaveable {mutableStateOf(ws.preferences.getString("githubRepo","").orEmpty())}
    var branch by rememberSaveable {mutableStateOf("")}
    var cloneStatus by remember {mutableStateOf("")}
    val connection=remember {GitHubConnection(ws.context)}
    val global=remember(ws){ws.isDeviceProject}
    var token by remember {mutableStateOf(connection.read())}
    var rememberLogin by rememberSaveable {mutableStateOf(true)}
    var login by remember {mutableStateOf(false)}
    var repo by remember {mutableStateOf("")}
    var archive by remember {mutableStateOf<PublicSnapshot?>(null)}
    var folder by remember {mutableStateOf("")}
    var entries by remember {mutableStateOf<List<GitEntry>>(emptyList())}
    var viewing by remember {mutableStateOf(false)}
    var account by remember {mutableStateOf(connection.name)}
    var text by remember {mutableStateOf("")}
    var path by remember {mutableStateOf("")}
    var local by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    fun load(block:suspend ()->Unit) {
        if(busy)return
        busy=true;error=""
        scope.launch {
            try {block()} catch(e:Exception){if(e is CancellationException) throw e;error=e.localizedMessage?.let(::workError).orEmpty()} finally{busy=false}
        }
    }
    fun browse(input:String,dir:String) = load {
        val slug=repoName(input)
        val suffix=dir.split('/').filter { it.isNotEmpty() }.joinToString("/"){Uri.encode(it)}
        val cached=archive?.takeIf { it.slug==slug && token.isBlank() }
        val content=if(cached!=null) cached.children(dir) else try {
            val list=withContext(Dispatchers.IO){JSONArray(api("repos/$slug/contents/$suffix",token))}
            (0 until list.length()).map {list.getJSONObject(it)}.filter {it.optString("type") in listOf("dir","file")}
                .map {GitEntry(it.getString("name"),it.getString("path"),it.getString("type"))}
        }catch(e:GitRateLimit){
            if(token.isNotBlank()) throw e
            val fresh=withContext(Dispatchers.IO){snapshot(slug)}
            archive=fresh
            fresh.children(dir)
        }
        entries=content.sortedWith(compareBy({it.type!="dir"},{it.name}))
        repo=slug;address=slug;folder=dir;viewing=true
        ws.preferences.edit().putString("githubRepo",slug).apply()
    }
    fun preview(entry:GitEntry)=load {
        val encoded=entry.path.split('/').joinToString("/"){Uri.encode(it)}
        val body=withContext(Dispatchers.IO){
            val saved=archive?.takeIf {it.slug==repo && token.isBlank()}?.files?.get(entry.path)
            val bytes=saved ?: run {
            val obj=JSONObject(api("repos/$repo/contents/$encoded",token))
            require(obj.getLong("size")<=512*1024 && obj.getString("encoding")=="base64"){"请选择 512 KB 以内的源码文件"}
            Base64.decode(obj.getString("content"),Base64.DEFAULT)
            }
            require(bytes.none{it==0.toByte()}){"请选择文本文件"}
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }
        path=entry.path;text=body;local=if(global)entry.name else entry.path
    }
    LaunchedEffect(incoming){
        if(incoming!=null){address=incoming;browse(incoming,"");consumed()}
    }
    SettingsSection(uiString(R.string.work_repository)){
        SettingsForm {
            AideInput(address,{address=it},label=uiString(R.string.work_repository_url_or_owner_repo),icon="graph",keyboardType=androidx.compose.ui.text.input.KeyboardType.Uri)
            Field(branch,{branch=it},uiString(R.string.work_branch_blank_for_default))
        }
        SettingsAction(uiString(R.string.work_clone_and_open_gradle_project),enabled=!busy && address.isNotBlank()){load {
            val slug=repoName(address)
            cloneStatus=uiString(R.string.work_cloning)+slug
            val id=withContext(Dispatchers.IO){cloneGradleProject(ws.context,slug,branch.trim(),token){cloneStatus=it}}
            openProject(id)
        }}
        if(remember(ws){!global && ws.hasOrigin()})SettingsAction(uiString(R.string.work_pull_current_branch),enabled=!busy){load {
            cloneStatus=withContext(Dispatchers.IO){ws.pullOrigin(token)}
            updated()
        }}
        if(cloneStatus.isNotEmpty() && error.isBlank())SettingsInfo(uiString(R.string.work_clone_status),cloneStatus)
        SettingsAction(uiString(R.string.work_browse_source),enabled=!busy && address.isNotBlank()){browse(address,"")}
        if(address.isNotBlank())SettingsLink("graph",uiString(R.string.work_open_on_github)){
            runCatching {repoName(address)}.onSuccess {slug->
                ws.context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/"+slug)))
            }.onFailure {error=it.localizedMessage?.let(::workError).orEmpty()}
        }
    }
    SettingsSection(uiString(R.string.work_account)){
        top.yukonga.miuix.kmp.basic.BasicComponent(title=if(account.isEmpty())uiString(R.string.work_connect_account) else account,
            summary=if(account.isEmpty())uiString(R.string.work_private_repositories_require_read_access_to) else null,onClick={login=!login},
            endActions={Glyph(if(login)"up" else "down",18)})
        PanelExpansion(login){Column {
            SettingsForm {
            top.yukonga.miuix.kmp.basic.TextField(token,{token=it;account=""},Modifier.fillMaxWidth(),label=uiString(R.string.work_read_only_github_token),keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Password),singleLine=true,visualTransformation=PasswordVisualTransformation())
            }
            ToggleRow(uiString(R.string.work_remember_on_this_device),rememberLogin){rememberLogin=it;if(!it)connection.clear()}
            if(account.isNotEmpty())SettingsAction(uiString(R.string.work_disconnect)){connection.clear();account="";token="";login=false;archive=null}
            Column {
                SettingsLink("lock",uiString(R.string.work_create_token)){ws.context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/settings/personal-access-tokens/new")))}
                SettingsAction(uiString(R.string.work_my_repositories),enabled=token.isNotBlank() && !busy){load {
                    val result=withContext(Dispatchers.IO){
                        val who=JSONObject(api("user",token)).getString("login")
                        who to JSONArray(api("user/repos?sort=pushed&per_page=100",token))
                    }
                    account=result.first
                    if(rememberLogin)connection.save(account,token)
                    entries=(0 until result.second.length()).map { val name=result.second.getJSONObject(it).getString("full_name");GitEntry(name,name,"repo") }
                    repo="";viewing=true
                }}
            }
        }}
    }
    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(error.isNotEmpty() && !viewing)SettingsCard {SettingsInfo(uiString(R.string.work_operation_failed),error)}
    val page=if(viewing || path.isNotEmpty())remember(repo,folder,path,text,entries){
        BrowserPage(repo,folder,path,text.take(1500),entries)
    }else null
    DialogRequest(page){current->
        val dialog=LocalDialogVisibility.current
        fun back(){if(current.file.isNotEmpty())path="" else viewing=false}
        WorkspaceDialog(onDismissRequest=::back,title=current.file.ifBlank {current.repository.ifBlank {uiString(R.string.work_my_repositories)}},text={
            PanelSwap(current,direction={from,to->to.depth.compareTo(from.depth)}){shown->
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(shown.file.isEmpty()){
                        if(shown.folder.isNotEmpty())WorkbenchButton({browse(shown.repository,shown.folder.substringBeforeLast('/',""))},enabled=!busy){Text(uiString(R.string.work_up)+shown.folder)}
                        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                        LazyColumn(Modifier.heightIn(max=360.dp)){
                            items(shown.entries,key={it.path}){entry->
                                val icon=when(entry.type){"repo"->"graph";"dir"->"files";else->"file"}
                                SettingsLink(icon,entry.name,enabled=!busy){
                                    when(entry.type){"repo"->browse(entry.path,"");"dir"->browse(shown.repository,entry.path);else->preview(entry)}
                                }
                            }
                        }
                    }else{
                        Text(shown.preview,maxLines=7,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall)
                        Field(local,{local=it},if(global)uiString(R.string.work_save_as) else uiString(R.string.work_save_path_in_project))
                        if(global)Text(if(directory.isEmpty())uiString(R.string.work_open_a_destination_folder_in_the) else
                            uiString(R.string.work_save_to)+directory.substringAfterLast('/')+uiString(R.string.work_track_changes_and_keep_existing_files),style=MaterialTheme.typography.bodySmall)
                        else if(runCatching {ws.file(local).exists()}.getOrDefault(false))Text(uiString(R.string.work_this_will_overwrite_the_file))
                    }
                    if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
                }
            }
        },confirmButton={
            if(current.file.isEmpty())WorkbenchButton({viewing=false}){Text(uiString(R.string.work_close))}
            else WorkbenchButton({
                val name=local
                val contents=text
                load {
                    val destination=withContext(Dispatchers.IO){
                        if(global)DeviceJournal(DeviceFiles(ws)).importGitHubText(directory,name,contents)
                        else {ws.write(name,contents);name}
                    }
                    dialog?.afterExit {openFile(destination)}
                    path="";viewing=false
                }
            },enabled=!busy && (!global || directory.isNotEmpty())){Text(uiString(R.string.work_import_and_edit))}
        },dismissButton={if(current.file.isNotEmpty())WorkbenchButton(::back){Text(uiString(R.string.work_back))}})
    }
}
