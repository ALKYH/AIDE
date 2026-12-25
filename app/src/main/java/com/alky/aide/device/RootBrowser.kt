package com.alky.aide

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable internal fun RootBrowser(mode:DeviceMode,close:()->Unit){
    val context=LocalContext.current
    var path by remember(mode) {mutableStateOf("/")}
    var revision by remember {mutableIntStateOf(0)}
    var entries by remember(mode,path,revision){mutableStateOf<List<String>?>(null)}
    var error by remember(mode,path,revision){mutableStateOf("")}
    LaunchedEffect(mode,path,revision){
        try {
            entries=DeviceAccess.listDirectory(context,path,mode).lineSequence().filter {it.isNotEmpty()}
                .sortedByDescending {it.endsWith("/")}.toList()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            error=when{
                e is java.io.IOException && mode==DeviceMode.ROOT->"未找到可用的 Root 服务，请到设置 → 工作区目录检查授权"
                e.message?.contains("Permission denied",ignoreCase=true)==true->mode.title+" 无权访问此目录"
                else->e.localizedMessage ?: "无法读取目录，请检查授权"
            }
        }
    }
    WorkspaceDialog(close,mode.title+" · 只读目录",text={
        key(path){
            LazyColumn(Modifier.heightIn(max=420.dp)){
                item {Text(path)}
                if(path!="/")item {SettingsAction("返回上级"){path=path.substringBeforeLast('/').ifBlank {"/"}}}
                when {
                    error.isNotEmpty()->item {Text(error)}
                    entries==null->item {Text("正在读取…")}
                    entries.isNullOrEmpty()->item {Text("空目录")}
                    else->items(entries.orEmpty()){name->
                        val dir=name.endsWith("/")
                        SettingsAction(name,enabled=dir){path=path.trimEnd('/')+"/"+name.dropLast(1)}
                    }
                }
            }
        }
    },confirmButton={WorkbenchButton(close){Text("关闭")}},
        dismissButton={WorkbenchButton({revision++},enabled=entries!=null || error.isNotEmpty()){Text("刷新")}})
}
