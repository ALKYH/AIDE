package com.alky.aide

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import java.nio.file.Files
import java.util.Date
import kotlin.concurrent.write
import kotlinx.coroutines.*

internal fun copyWorkspaceText(context:Context,label:String,text:String){
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label,text))
}

internal enum class FileAction(val label:String){
    INFO("详细信息"), MOVE("重命名或移动"), COPY("复制文件"), MKDIR("新建文件夹"), DELETE("删除")
}
internal data class FileRequest(val action:FileAction,val path:String,val directory:Boolean,val openError:String?=null)

private fun Workspace.entry(path:String):File{
    val canonical=file(path)
    require(canonical==File(root.canonicalFile,path)){"路径包含符号链接"}
    return canonical
}

private fun Workspace.applyFileRequest(request:FileRequest,destination:String)=checkoutLock.write {
    check(WorkspaceStorage.prefs(context).getString("root."+projectId,null)==root.path){"工作区位置已改变，请重新打开"}
    val source=if(request.path.isEmpty() && request.action==FileAction.MKDIR)root else entry(request.path)
    require(source.exists() && source.isDirectory==request.directory){"条目已更改，请刷新目录"}
    val target=if(request.action!=FileAction.DELETE)entry(destination) else null
    if(target!=null){
        require(target.parentFile?.isDirectory==true){"目标目录不存在"}
        require(!target.exists()){"目标已存在"}
    }
    synchronized(this){
        invalidateBuild()
        when(request.action){
            FileAction.MKDIR->Files.createDirectory(requireNotNull(target).toPath())
            FileAction.MOVE->{
                require(!source.isDirectory || !requireNotNull(target).toPath().startsWith(source.toPath())){"不能移入自身目录"}
                Files.move(source.toPath(),requireNotNull(target).toPath())
            }
            FileAction.COPY->{
                require(source.isFile){"请选择文件"}
                val output=requireNotNull(target)
                val temporary=Files.createTempFile(output.parentFile!!.toPath(),".aide-copy-",".tmp")
                try {
                    Files.newOutputStream(temporary).use {out->source.inputStream().use {it.copyTo(out)}}
                    Files.move(temporary,output.toPath())
                }finally{Files.deleteIfExists(temporary)}
            }
            FileAction.DELETE->{
                if(source.isDirectory)require(source.list()?.isEmpty()==true){"文件夹非空，请先移出或删除其中的条目"}
                Files.delete(source.toPath())
            }
            FileAction.INFO->error("请选择文件操作")
        }
    }
    Unit
}

@Composable internal fun WorkspaceFileDialog(ws:Workspace,request:FileRequest,close:()->Unit,open:(String)->Unit,
    changed:(String?,String?)->Unit){
    val action=request.action
    val path=request.path
    val name=path.substringAfterLast('/')
    var value by rememberSaveable(request){mutableStateOf(when(action){
        FileAction.COPY->{
            val stem=name.substringBeforeLast('.',name).ifEmpty {name}
            path.removeSuffix(name)+stem+"-副本"+name.removePrefix(stem)
        }
        FileAction.MOVE->path
        FileAction.MKDIR->if(path.isEmpty())"" else "$path/"
        else->""
    })}
    val scope=rememberCoroutineScope()
    var busy by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf(request.openError.orEmpty())}
    val lifecycle=LocalDialogVisibility.current
    var metadata by remember {mutableStateOf<List<Pair<String,String>>>(emptyList())}
    LaunchedEffect(request){
        if(action==FileAction.INFO)try{
            metadata=withContext(Dispatchers.IO){
                val file=ws.entry(path)
                require(file.exists()){uiString(R.string.work_item_removed)}
                buildList {
                    add(uiString(R.string.work_type) to if(file.isDirectory)uiString(R.string.work_folder) else uiString(R.string.work_files_tab))
                    if(file.isFile)add(uiString(R.string.work_size) to (android.text.format.Formatter.formatFileSize(ws.context,file.length())+" · "+file.length()+" B"))
                    add(uiString(R.string.work_modified) to java.text.DateFormat.getDateTimeInstance().format(Date(file.lastModified())))
                }
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_read_failed)}
    }
    WorkspaceDialog(onDismissRequest={if(!busy)close()},title=if(action==FileAction.INFO)uiString(R.string.work_item_details) else if(action==FileAction.DELETE)uiString(R.string.work_delete) else workLabel(action.label),
        text={Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.onSurface.copy(alpha=.045f),RoundedCornerShape(16.dp))
                .padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)){
                WorkspaceFileIcon(name,request.directory)
                DetailField(if(action==FileAction.MKDIR)uiString(R.string.work_parent_directory) else uiString(R.string.work_project_path),path.ifEmpty {"/"},true)
            }
            when(action){
                FileAction.INFO->metadata.forEach {(label,text)->DetailField(label,text)}
                FileAction.DELETE->Text(if(request.directory)uiString(R.string.work_delete_this_empty_folder) else uiString(R.string.work_delete_this_file),style=workspaceBody(),color=MaterialTheme.colorScheme.error)
                else->Field(value,{if(!busy){value=it;error=""}},uiString(R.string.work_destination_in_project))
            }
            if(error.isNotEmpty())Text(error,Modifier.fillMaxWidth().background(
                MaterialTheme.colorScheme.error.copy(alpha=.085f),RoundedCornerShape(14.dp))
                .padding(horizontal=12.dp,vertical=10.dp),style=workspaceBody(),color=MaterialTheme.colorScheme.error)
        }},confirmButton={
            if(action!=FileAction.INFO || error.isEmpty())WorkbenchButton({
                if(action==FileAction.INFO){
                    val navigate={open(path)}
                    if(lifecycle!=null)lifecycle.afterExit(navigate) else navigate()
                    close()
                }else if(!busy){
                    busy=true
                    scope.launch {
                        try{
                            val dest=value.trim()
                            withContext(Dispatchers.IO){ws.applyFileRequest(request,dest)}
                            changed(path.takeIf {action==FileAction.MOVE || action==FileAction.DELETE},dest.takeIf {action==FileAction.MOVE})
                            close()
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){error=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_file_operation_failed)}
                        finally{busy=false}
                    }
                }
            },enabled=!busy && when(action){FileAction.INFO->metadata.isNotEmpty();FileAction.DELETE->true;else->value.isNotBlank() && !value.endsWith('/') && value!=path}){
                Text(if(busy)uiString(R.string.work_working) else when(action){FileAction.INFO->if(request.directory)uiString(R.string.work_open_folder) else uiString(R.string.work_open_editor);FileAction.DELETE->uiString(R.string.work_delete);else->uiString(R.string.work_ok)})
            }
        },dismissButton={WorkbenchButton(close,enabled=!busy){Text(if(action==FileAction.INFO)uiString(R.string.work_close) else uiString(R.string.work_cancel))}})
}
