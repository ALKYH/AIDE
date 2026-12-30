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
    var entries by remember(mode,path,revision){mutableStateOf<DirectoryPage?>(null)}
    var error by remember(mode,path,revision){mutableStateOf("")}
    LaunchedEffect(mode,path,revision){
        try {
            entries=DeviceAccess.directory(context,path,mode)
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            error=when{
                e is java.io.IOException && mode==DeviceMode.ROOT->uiString(R.string.extra_rootbrowser_root)
                e.message?.contains("Permission denied",ignoreCase=true)==true->mode.title+uiString(R.string.extra_rootbrowser_access)
                else->e.localizedMessage ?: uiString(R.string.extra_rootbrowser_denied)
            }
        }
    }
    WorkspaceDialog(close,mode.title+uiString(R.string.extra_rootbrowser_readonly),text={
        key(path){
            LazyColumn(Modifier.heightIn(max=420.dp)){
                item {Text(path)}
                if(path!="/")item {SettingsAction(uiString(R.string.extra_rootbrowser_up)){path=path.substringBeforeLast('/').ifBlank {"/"}}}
                when {
                    error.isNotEmpty()->item {Text(error)}
                    entries==null->item {Text(uiString(R.string.extra_rootbrowser_loading))}
                    entries?.entries?.isEmpty()==true && entries?.truncated!=true->item {Text(uiString(R.string.extra_rootbrowser_empty))}
                    else->{
                        items(entries?.entries.orEmpty().sortedByDescending {it.directory},key={it.path}){entry->
                            val name=entry.path.substringAfterLast('/')
                            SettingsAction(if(entry.directory)"$name/" else name,enabled=entry.directory){path=entry.path}
                        }
                        if(entries?.truncated==true)item {Text(DirectoryPage.truncation)}
                    }
                }
            }
        }
    },confirmButton={WorkbenchButton(close){Text(uiString(R.string.extra_rootbrowser_close))}},
        dismissButton={WorkbenchButton({revision++},enabled=entries!=null || error.isNotEmpty()){Text(uiString(R.string.extra_rootbrowser_refresh))}})
}
