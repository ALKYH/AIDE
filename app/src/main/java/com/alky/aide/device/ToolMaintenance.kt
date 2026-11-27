package com.alky.aide

import top.yukonga.miuix.kmp.basic.LinearProgressIndicator

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.*

private fun mib(bytes:Long)="%.1f MiB".format(Locale.ROOT,bytes/1048576.0)

@Composable internal fun ToolMaintenance(openEnvironment:()->Unit){
    val context=LocalContext.current
    val prefs=remember(context){ToolDownloads.prefs(context)}
    val activity by ToolDownloads.activity.collectAsState()
    val scope=rememberCoroutineScope()
    var confirm by remember {mutableStateOf<OptionalTool?>(null)}
    var feedback by remember {mutableStateOf("")}
    val largePages=remember {android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)>4096}
    SettingsSection("按需组件"){
        SettingsAction("检查更新",enabled=OptionalTool.entries.any {activity[it]?.busy!=true}){
            OptionalTool.entries.filter {activity[it]?.busy!=true}.forEach {ToolDownloads.check(context,it)}
        }
    }
    OptionalTool.entries.forEach {tool->key(tool){
        val active by pref(prefs,"active."+tool.name,"")
        val offer by pref(prefs,"offer."+tool.name,"")
        val current=remember(active,activity[tool]){ToolDownloads.local(context,tool)}
        val available=remember(offer){ToolDownloads.available(context,tool)}
        val bytes=remember(offer){ToolDownloads.downloadSize(context,tool)}
        val update=current!=null && compareToolVersions(available,current.version)>0
        val job=activity[tool]
        val title=when(tool){OptionalTool.TERMUX->"准备终端 · Termux";OptionalTool.JADX->"阅读源码 · JADX";OptionalTool.APKTOOL->"编辑与回编译 · Apktool"}
        val icon=when(tool){OptionalTool.TERMUX->"term";OptionalTool.JADX->"code";OptionalTool.APKTOOL->"release"}
        val installed=if(tool==OptionalTool.TERMUX)runCatching {context.packageManager.getPackageInfo("com.termux",0).versionName}.getOrNull() else null
        WorkflowCard(icon,title,job?.label ?: installed?.let {"设备已安装 · "+it} ?: current?.let {"已下载 · "+it.version} ?: "未下载 · "+available){
                SettingsInfo("用途",tool.purpose,"info")
                SettingsInfo("可用版本",available,"release")
                if(bytes>0)SettingsInfo("下载大小",mib(bytes),"files")
                if(installed!=null)SettingsInfo("设备版本",installed,"term")
                SettingsInfo("本地下载",current?.let {"${it.version} · ${mib(it.bytes)}"} ?: "尚未下载")
                if(update && bytes>0)SettingsInfo("更新大小",mib(bytes))
                if(job!=null){
                    if(job.busy && job.total>0)LinearProgressIndicator(progress=(job.received.toFloat()/job.total).coerceIn(0f,1f),modifier=Modifier.fillMaxWidth())
                    else if(job.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                    SettingsInfo("下载状态",job.label+if(job.busy && job.received>0)" · "+mib(job.received) else "")
                }
                FlowRow(Modifier.padding(horizontal=16.dp,vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    WorkbenchButton({ToolDownloads.fetch(context,tool)},enabled=job?.busy!=true,emphasis=WorkbenchEmphasis.Secondary){
                        Text(if(current==null)"下载" else if(update)"更新至 $available" else "重新下载")
                    }
                    if(current!=null)WorkbenchButton({confirm=tool},enabled=job?.busy!=true){Text("清理")}
                    if(tool==OptionalTool.TERMUX && current!=null) WorkbenchButton({
                        scope.launch {
                            try{
                                if(largePages)context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/apps/details?id=com.termux")))
                                else {
                                    val uri=withContext(Dispatchers.IO){ToolDownloads.installer(context)}
                                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                }
                            }catch(e:Exception){feedback=e.localizedMessage.orEmpty()}
                        }
                    },enabled=job?.busy!=true){Text(if(largePages)"兼容版" else "安装")}
                }
        }
        if(tool==OptionalTool.TERMUX)WorkflowCard("settings","配置编译环境","JDK、Android SDK 与 Gradle"){
            val guide=remember(context){context.getSharedPreferences("first-run",0)}
            val details by pref(guide,"envDetails","")
            if(details.isBlank())SettingsInfo("检测状态","尚无检测结果")
            else EnvironmentDetails(details)
            SettingsLink("term","打开环境配置",open=openEnvironment)
        }
    }}
    if(feedback.isNotEmpty())SettingsCard {SettingsInfo("操作结果",feedback)}
    DialogRequest(confirm){tool->WorkspaceDialog(onDismissRequest={confirm=null},title="清理"+tool.title+"？",
        text={Text("将释放 AIDE 保存的下载文件。下次使用时会重新下载。")},
        confirmButton={WorkbenchButton({confirm=null;ToolDownloads.clear(context,tool)}){Text("清理下载文件")}},
        dismissButton={WorkbenchButton({confirm=null}){Text("取消")}})}
}
