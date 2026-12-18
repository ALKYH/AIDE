package com.alky.aide

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

@Composable internal fun TermuxAccess(context:Context){
    val runtime=TermuxRuntime
    val pack=remember(context){runtime.pack(context)}
    if(pack==null || !runtime.supported(context)){
        SettingsInfo("内置 Bash 不可用","当前仅支持 ARM64 和 x86_64。可使用完整 Termux 运行命令。")
        return
    }
    val progress by runtime.status.collectAsState()
    val execution by runtime.execution.collectAsState()
    val action=progress
    val installed=remember(action?.busy,action?.label){runtime.installed(context)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)runtime.prepare(context,uri)
    }
    var confirm by remember {mutableStateOf(false)}
    val bytes=pack.archive.size
    val title="Termux Bash "+pack.version
    val detail=when {
        execution!=null -> execution.orEmpty()
        action?.busy==true ->action.label
        installed -> "已就绪 · 支持 Bash 和 Android 系统命令"
        action!=null -> action.label
        else -> "首次运行下载约 "+((bytes+1048575)/1048576)+" MiB。无需外部应用。"
    }
    Column(Modifier.fillMaxWidth()){
        SettingsInfo(title,detail)
        if(action?.busy==true){
            SettingsForm {
                if(action.total>0)LinearProgressIndicator(progress=(action.received.toFloat()/action.total).coerceIn(0f,1f),modifier=Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                WorkbenchButton({runtime.cancel()}){Text("取消部署")}
            }
        }else if(installed)SettingsAction("移除运行库","保留终端主目录与项目文件",enabled=execution==null){confirm=true}
        else {
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                WorkbenchButton({runtime.prepare(context)},emphasis=WorkbenchEmphasis.Primary){Text("下载并部署")}
                WorkbenchButton({picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}){Text("导入 ZIP")}
            }
            SettingsInfo("离线安装包",pack.archive.name)
        }
    }
    if(confirm)WorkspaceDialog({confirm=false},"移除 Bash 运行库？",text={
        Text("将清理内置终端的运行库。下次使用时需要重新部署。")
    },confirmButton={WorkbenchButton({confirm=false;runtime.remove(context)}){Text("移除")}},
        dismissButton={WorkbenchButton({confirm=false}){Text("取消")}})
}

@Composable internal fun TermuxInstallation(context:Context){
    SettingsSection("内置终端"){
        TermuxAccess(context)
        SettingsInfo("使用范围","以 AIDE 权限在项目目录执行手动命令。使用 pkg、JDK 或 Gradle 构建请配置完整 Termux。")
        SettingsLink("book","运行库与源码","Termux 官方 bootstrap · Bash GPL 3.0"){
            val tag=TermuxRuntime.pack(context)?.tag.orEmpty()
            val url="https://github.com/termux/termux-packages/releases/tag/"+Uri.encode(tag)
            runCatching {context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
        }
    }
}
