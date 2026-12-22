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

@Composable internal fun RootBrowser(close:()->Unit){
    val context=LocalContext.current
    var path by remember {mutableStateOf("/")}
    var revision by remember {mutableIntStateOf(0)}
    var entries by remember(path,revision){mutableStateOf<List<String>?>(null)}
    var error by remember(path,revision){mutableStateOf("")}
    LaunchedEffect(path,revision){
        try {
            entries=DeviceAccess.listRoot(context,path).lineSequence().filter {it.isNotEmpty()}
                .sortedByDescending {it.endsWith("/")}.toList()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage ?: "无法读取目录"}
    }
    WorkspaceDialog(close,"根目录 · 只读",text={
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
