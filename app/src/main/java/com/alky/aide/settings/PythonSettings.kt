package com.alky.aide

import android.content.SharedPreferences
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream

@Composable internal fun PythonPermission(settings: SharedPreferences) {
    var groups by pref(settings,"toolGroups",toolGroups.keys.joinToString(","))
    var denied by pref(settings,"agentDeniedTools","")
    SettingsSwitch("允许助手运行 Python",pythonGroup in groups.split(',') && pythonTool !in denied.split(','),
        summary="授权后，工具调用仍遵循助手审批规则"){on->
        val enabled=groups.split(',').filter(String::isNotBlank).toMutableSet()
        if(on){enabled.add(pythonGroup);denied=denied.split(',').filter {it!=pythonTool}.joinToString(",")}else enabled.remove(pythonGroup)
        groups=enabled.joinToString(",")
    }
}

@Composable internal fun PythonSettings(settings:SharedPreferences,project:String,extensions:()->Unit) {
    val ctx=LocalContext.current
    val engine=remember(ctx,project){AgentPython(ctx,project)}
    val scope=rememberCoroutineScope()
    var persist by pref(settings,"pythonPersist","开")
    var heap by pref(settings,"pythonHeap","2")
    var quota by pref(settings,"pythonQuota","128")
    var timeout by pref(settings,"pythonTimeout","10")
    var busy by remember {mutableStateOf(false)}
    var checking by remember {mutableStateOf(false)}
    var checkResult by remember {mutableStateOf("")}
    var notice by remember {mutableStateOf("")}
    var sizes by remember {mutableStateOf(0L to 0L)}
    var choice by pref(settings,"pythonEngine","自动")
    var paths by remember {mutableStateOf(emptyList<String>())}
    var showFiles by rememberSaveable {mutableStateOf(false)}
    var selected by rememberSaveable {mutableStateOf("")}
    var envText by remember {mutableStateOf("")}
    var editEnv by rememberSaveable {mutableStateOf(false)}
    var draftEnv by rememberSaveable {mutableStateOf("")}
    var cleanup by remember {mutableStateOf<Boolean?>(null)}
    suspend fun refresh(){
        val data=engine.storage { store->
            Triple(store.projectBytes() to store.usedBytes(),store.environmentText(),runCatching {
                val saved=store.read()
                (0 until saved.length()).mapNotNull {saved.getJSONObject(it).takeIf {entry->entry.has("b")}?.getString("p")}
            })
        }
        sizes=data.first
        envText=data.second
        paths=data.third.getOrThrow()
    }
    fun task(selfTest:Boolean=false,action:suspend ()->String){
        if(busy)return
        busy=true
        checking=selfTest
        scope.launch {
            try {val result=action();if(selfTest)checkResult=result else notice=result;refresh()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){val message=e.localizedMessage ?: "操作失败";if(selfTest)checkResult=message else notice=message}
            finally {busy=false;checking=false}
        }
    }
    LaunchedEffect(engine){try {refresh()}catch(e:Exception){if(e is CancellationException)throw e;notice=e.localizedMessage.orEmpty()}}
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)task {
            val limit=(quota.toIntOrNull() ?: 128).coerceIn(1,256)*1024
            val (name,content)=withContext(Dispatchers.IO){
                val resolver=ctx.contentResolver
                val name=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {cursor->
                    if(cursor.moveToFirst())cursor.getString(0) else null
                } ?: error("文件没有名称")
                require('/' !in name && '\\' !in name && name !in setOf("lib",".","..")){"请选择普通文件"}
                val bytes=ByteArrayOutputStream()
                requireNotNull(resolver.openInputStream(uri)).use {input->
                    val buffer=ByteArray(8192)
                    while(true){
                        val n=input.read(buffer)
                        if(n<0)break
                        require(bytes.size()+n<=limit){"文件超过项目配额"}
                        bytes.write(buffer,0,n)
                    }
                }
                name to bytes.toByteArray().toHexString()
            }
            engine.storage {store->
                val files=store.read()
                check((0 until files.length()).none {files.getJSONObject(it).getString("p")==name}){"同名虚拟文件已存在"}
                files.put(JSONObject().put("p",name).put("b",content))
                store.write(files,limit)
                "已导入 /work/$name"
            }
        }
    }
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null)task {
            val bytes=engine.storage {store->
                val files=store.read()
                (0 until files.length()).map {files.getJSONObject(it)}.first {it.getString("p")==selected}.getString("b").hexToByteArray()
            }
            withContext(Dispatchers.IO){requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use {it.write(bytes)}}
            "已导出 $selected"
        }
    }
    SettingsSection("解释器"){
        PythonPermission(settings)
        SettingsChoice("运行引擎",listOf("自动","CPython","MicroPython"),choice,
            "自动模式优先使用已安装的 CPython，未安装时使用内置 MicroPython。"){choice=it;checkResult=""}
        SettingsLink("code",pythonExtensionsPage,"安装 CPython · 扩展库 · 项目工具",open=extensions)
        SettingsInfo("运行边界","每次启动独立进程。可用虚拟文件和纯 Python 模块，无法访问网络、系统命令或真实项目目录。")
        SettingsAction("运行隔离环境自检",if(checking)"正在启动隔离进程…" else checkResult.ifEmpty {"验证解释器、虚拟工作目录及数值计算"},!busy){task(true) {engine.run(pythonCheck,diagnostic=true)}}
        SettingsInfo("本地助手用法","/python print(sum(range(10)))")
    }
    SettingsSection("执行限制"){
        SettingsChoice("超时（秒）",listOf("3","10","30"),timeout){timeout=it}
        if(choice!="CPython")SettingsChoice("MicroPython 堆（MiB）",listOf("1","2","4"),heap){heap=it}
        SettingsChoice("持久文件配额（KiB）",listOf("64","128","256"),quota){quota=it}
    }
    SettingsSection("虚拟文件"){
        SettingsAction("项目环境变量","通过 os.environ 和 os.getenv() 读取",!busy){draftEnv=envText;editEnv=true}
        SettingsSwitch("跨次保留虚拟文件",persist=="开",summary="全局偏好。按项目分别保存 /work，失败时回滚；关闭后使用空白环境。/tmp 每次释放。"){persist=if(it)"开" else "关"}
        SettingsAction("导入文件到 /work","通过系统选择器复制一份文件",!busy && persist=="开"){importer.launch(arrayOf("*/*"))}
        SettingsAction("导出虚拟文件","已保存 ${paths.size} 个文件",!busy && paths.isNotEmpty()){showFiles=true}
        SettingsInfo("虚拟存储占用","当前项目 ${sizes.first} B · 全部项目 ${sizes.second} B / 4 MiB")
        SettingsAction("清理当前项目",enabled=!busy && sizes.first>0){cleanup=false}
        SettingsAction("清理所有 Python 环境",enabled=!busy && sizes.second>0){cleanup=true}
    }
    if((busy && !checking) || notice.isNotEmpty())SettingsSection("执行结果"){SettingsInfo(if(busy)"正在处理" else "结果",notice)}
    val envError=remember(draftEnv){runCatching {PythonFiles.parseEnvironment(draftEnv)}.exceptionOrNull()?.message}
    DialogWhen(editEnv){WorkspaceDialog(onDismissRequest={editEnv=false},title="项目环境变量",text={
        Column {
            AideInput(draftEnv,{draftEnv=it.take(4096)},label="每行一个 NAME=value",hint="MODE=debug",maxLines=8)
            if(envError!=null)Text(envError)
        }
    },confirmButton={WorkbenchButton({val text=draftEnv;editEnv=false;task {engine.storage {it.setEnvironment(text)};"已保存环境变量"}},enabled=envError==null){Text("保存")}},
        dismissButton={WorkbenchButton({editEnv=false}){Text("取消")}})}
    DialogWhen(showFiles){WorkspaceDialog(onDismissRequest={showFiles=false},title="选择要导出的文件",text={
        LazyColumn(Modifier.heightIn(max=360.dp)){items(paths,key={it}){path->
            SettingsAction(path){selected=path;showFiles=false;exporter.launch(path.substringAfterLast('/'))}
        }}
    },confirmButton={WorkbenchButton({showFiles=false}){Text("关闭")}})}
    DialogRequest(cleanup){all->WorkspaceDialog(onDismissRequest={cleanup=null},title=if(all)"清理所有 Python 环境？" else "清理当前项目的 Python 环境？",
        text={Text("所选范围内保留的虚拟文件、项目模块、自定义工具和环境变量将被删除。")},
        confirmButton={WorkbenchButton({cleanup=null;task {engine.storage {it.clear(all)};"已清理虚拟文件"}}){Text("清理")}},
        dismissButton={WorkbenchButton({cleanup=null}){Text("取消")}})}
}
