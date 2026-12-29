package com.alky.aide

import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*


@Composable private fun storageAccess(ready:()->Unit,notice:(String)->Unit):()->Unit {
    val ctx=LocalContext.current
    val settings=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(Build.VERSION.SDK_INT>=30 && Environment.isExternalStorageManager())ready() else notice("尚未授权。可继续使用私有或默认外部目录。")
    }
    val legacy=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        if(it)ready() else notice("尚未授权访问共享目录")
    }
    return {
        try {
            if(Build.VERSION.SDK_INT>=30){
                if(Environment.isExternalStorageManager())ready()
                else settings.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+ctx.packageName)))
            } else if(ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED)ready()
            else legacy.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }catch(e:Exception){notice(e.localizedMessage.orEmpty())}
    }
}

@Composable internal fun StorageSettings(ws:Workspace,canMove:Boolean, newProjectsOnly:Boolean = false){
    val ctx=LocalContext.current
    val prefs=WorkspaceStorage.prefs(ctx)
    val mode by pref(prefs,"default",WorkspaceStorage.external)
    var notice by rememberSaveable {mutableStateOf("")}
    var custom by rememberSaveable {mutableStateOf("")}
    var confirm by rememberSaveable {mutableStateOf(false)}
    var copying by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun choose(location:String){
        runCatching {
            WorkspaceStorage.verifyBase(ctx,location)
            prefs.edit().putString("default",location).apply()
        }.onSuccess {notice="新建和导入的项目将使用此位置"}.onFailure {notice=it.localizedMessage.orEmpty()}
    }
    val grant=storageAccess({if(custom.isNotEmpty())choose(custom)},{notice=it})
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null)runCatching {
            val path=WorkspaceStorage.selectedFolder(ctx,uri)
            ctx.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            custom=path.path
            if(runCatching { WorkspaceStorage.verifyBase(ctx,custom) }.isSuccess)choose(custom)
            else notice="Git 需要直接读写此目录。请授权文件访问，或选择默认外部目录。"
        }.onFailure {notice=it.localizedMessage.orEmpty()}
    }
    if (!newProjectsOnly) DirectoryAccessSettings(ctx.getSharedPreferences("studio",0))
    val content: @Composable ColumnScope.() -> Unit = {
        val outside=WorkspaceStorage.title(WorkspaceStorage.external)
        val inside=WorkspaceStorage.title(WorkspaceStorage.internal)
        val detail=when(mode){
            WorkspaceStorage.external->"应用专属目录，无需授权"
            WorkspaceStorage.internal->"仅 AIDE 可访问"
            else->"本机或 SD 卡"
        }
        SettingsChoice(if(newProjectsOnly)"新项目位置" else "默认位置",listOf(outside,inside,"自选目录"),WorkspaceStorage.title(mode),summary=detail){label->
            when(label){
                outside->{custom="";choose(WorkspaceStorage.external)}
                inside->{custom="";choose(WorkspaceStorage.internal)}
                else->picker.launch(null)
            }
        }
        val path=runCatching {WorkspaceStorage.base(ctx,mode).path}.getOrDefault(mode)
        if(mode.startsWith("/"))SettingsLink("files","选择其他目录",path){picker.launch(null)}
        else if (!newProjectsOnly) SettingsInfo("存储路径",path)
        if((newProjectsOnly || ws.isDeviceProject) && notice.isNotBlank())SettingsInfo("保存状态",notice)
        if(custom.isNotEmpty() && custom!=mode)SettingsAction("授权并使用所选目录",custom){grant()}
    }
    if (newProjectsOnly) {
        SettingsCard(content=content)
        return
    }
    SettingsSection("新项目",content)
    if(!ws.isDeviceProject)SettingsSection("当前工作区"){
        SettingsInfo("项目路径",ws.root.path)
        if(prefs.getString("mode."+ws.projectId,null)!=mode){
            SettingsAction(if(copying)"复制中…" else "将当前项目迁至默认位置",if(canMove)null else "项目任务结束后可迁移",
                enabled=canMove && !copying){confirm=true}
        }
        if(notice.isNotBlank())SettingsInfo("迁移状态",notice)
    }
    DialogRequest(if(copying)true else if(confirm)false else null){inProgress->
        WorkspaceDialog(onDismissRequest={if(!inProgress)confirm=false},title=if(inProgress)"正在复制工作区" else "切换当前项目目录？",
            text={PanelSwap(inProgress){working->
                if(working)LinearProgressIndicator(Modifier.fillMaxWidth())
                else Text("将复制源码和仓库到所选位置，完成后重新打开项目。原目录保留。")
            }},confirmButton={if(!inProgress)WorkbenchButton({
                confirm=false;copying=true
                scope.launch {
                    try{withContext(Dispatchers.IO){WorkspaceStorage.relocate(ws,mode)}}
                    catch(e:Exception){notice=e.localizedMessage.orEmpty()}finally{copying=false}
                }
            }){Text("复制并切换")}},dismissButton={if(!inProgress)WorkbenchButton({confirm=false}){Text("取消")}})
    }
}

@Composable internal fun StorageRecovery(message:String,custom:Boolean,retry:()->Unit,projects:()->Unit){
    var notice by remember {mutableStateOf(message)}
    val grant=storageAccess(retry,{notice=it})
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),verticalArrangement=Arrangement.Center){
        Text("工作区暂不可用",style=MaterialTheme.typography.headlineSmall)
        Text(notice,Modifier.padding(vertical=12.dp))
        WorkbenchButton(retry,emphasis=WorkbenchEmphasis.Primary){Text("重新打开")}
        if(custom)WorkbenchButton(grant){Text("恢复目录访问权限")}
        WorkbenchButton(projects){Text("选择其他项目")}
    }
}
