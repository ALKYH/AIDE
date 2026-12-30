package com.alky.aide

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class BrowserAction(val title:String){
    Create("新建文件"),Mkdir("新建文件夹"),Rename("重命名"),Move("移动文件"),Copy("复制文件"),
    Delete("删除条目"),Forget("移除授权"),Info("详细信息")
}

// Keep the expected source in memory only, from the time the user chose the
// operation. Going through the destination picker must never refresh this value.
internal class BrowserClip(val entry:DeviceEntry,val action:BrowserAction,val bytes:ByteArray)
internal class BrowserTask(val action:BrowserAction,val parent:String,val entry:DeviceEntry?=null,val captured:ByteArray?=null)

@Composable internal fun BrowserDialog(request:BrowserTask,journal:DeviceJournal,roots:Map<String,String>,
    locked:Boolean,close:()->Unit,complete:(String)->Unit){
    val entry=request.entry
    val path=entry?.path.orEmpty()
    val name=entry?.name.orEmpty()
    val action=request.action
    val files=journal.files
    val scope=rememberCoroutineScope()
    val lifecycle=LocalDialogVisibility.current
    val touch=LocalTouch.current
    val named=action in setOf(BrowserAction.Mkdir,BrowserAction.Create,BrowserAction.Move,BrowserAction.Copy,BrowserAction.Rename)
    val readFirst=action==BrowserAction.Rename || action==BrowserAction.Delete && entry?.directory==false
    var expected by remember {mutableStateOf(request.captured)}
    var failure by remember {mutableStateOf("")}
    var submitting by remember {mutableStateOf(false)}
    var value by rememberSaveable {
        val default=if(action==BrowserAction.Copy && path.deviceParent()==request.parent){
            val stem=name.substringBeforeLast('.',name).ifEmpty {name}
            stem+"-副本"+name.removePrefix(stem)
        }else name
        mutableStateOf(default)
    }
    val destination=if(named)request.parent+"/"+value.trim() else path
    val blocked=submitting || locked || (readFirst && expected==null)
    LaunchedEffect(request){
        if(readFirst)try{
            expected=withContext(Dispatchers.IO){checkNotNull(files.read(path)){uiString(R.string.work_file_moved_or_deleted)}}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){failure=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_cannot_verify_this_version_refresh_the)}
    }
    fun confirm(){
        if(blocked || submitting)return
        submitting=true
        failure=""
        scope.launch {
            try {
                withContext(Dispatchers.IO){
                    if(named)require(deviceName(value.trim()) && files.valid(destination)){uiString(R.string.work_enter_a_name_without_path_separators)}
                    when(action){
                        BrowserAction.Create->journal.save(destination,null,byteArrayOf(),DeviceAuthor(tool="新建文件"))
                        BrowserAction.Mkdir->journal.mkdir(destination)
                        BrowserAction.Delete->if(entry?.directory==true)journal.rmdir(path)
                            else journal.save(path,checkNotNull(expected),null,DeviceAuthor(tool="删除文件"))
                        BrowserAction.Move,BrowserAction.Rename->journal.move(path,destination,checkNotNull(expected),DeviceAuthor(tool=action.title))
                        BrowserAction.Copy->{
                            val source=checkNotNull(expected)
                            check(source.contentEquals(files.read(path))){uiString(R.string.work_source_changed_select_the_file_again)}
                            journal.save(destination,null,source,DeviceAuthor(tool="复制文件"))
                        }
                        BrowserAction.Forget->files.forget(path)
                        BrowserAction.Info->Unit
                    }
                }
                touch?.play(TouchCue.Success)
                if(lifecycle==null)complete(destination) else {
                    lifecycle.afterExit {complete(destination)}
                    close()
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                failure=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_check_the_file_and_permissions)
                touch?.play(TouchCue.Failure)
                submitting=false
            }
        }
    }
    WorkspaceDialog(onDismissRequest={if(!submitting)close()},title=if(action==BrowserAction.Rename)uiString(R.string.work_rename) else workLabel(action.title),
        text={Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            if(path.isNotEmpty())DetailField(uiString(R.string.work_location),path.deviceLabel(roots),true)
            when(action){
                BrowserAction.Info->if(entry!=null){
                    DetailField(uiString(R.string.work_type),if(entry.directory)uiString(R.string.work_folder) else uiString(R.string.work_files_tab))
                    if(!entry.directory && entry.size>=0)DetailField(uiString(R.string.work_size),Formatter.formatFileSize(files.ws.context,entry.size)+" · "+entry.size+" B")
                    if(entry.modified>0)DetailField(uiString(R.string.work_modified),DateFormat.getDateTimeInstance().format(Date(entry.modified)))
                    DetailField(uiString(R.string.work_access),when{!entry.available->uiString(R.string.work_unavailable);entry.writable->uiString(R.string.work_read_and_write);else->uiString(R.string.work_read_only_badge)})
                    if(entry.detail.isNotBlank())DetailField(uiString(R.string.work_description_label),workDeviceDetail(entry.detail))
                    DetailField(uiString(R.string.work_workspace_path),path,true)
                }
                BrowserAction.Delete->Text(if(entry?.directory==true)uiString(R.string.work_delete_this_folder_it_must_be) else uiString(R.string.work_delete_this_file_the_deletion_will))
                BrowserAction.Forget->Text(uiString(R.string.work_remove_this_location_from_the_project))
                else->{
                    if(action!=BrowserAction.Rename)DetailField(uiString(R.string.work_destination_folder),request.parent.deviceLabel(roots),true)
                    AideInput(value,{value=it;failure=""},label=if(action==BrowserAction.Mkdir)uiString(R.string.work_folder_name) else uiString(R.string.work_file_name),
                        enabled=!submitting && (!readFirst || expected!=null),clearable=true)
                    if(readFirst && expected==null && failure.isBlank())Text(uiString(R.string.work_checking_version),style=MaterialTheme.typography.bodySmall)
                }
            }
            if(failure.isNotEmpty())Text(failure,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
        }},
        confirmButton={
            if(action==BrowserAction.Info)WorkbenchButton(close){Text(uiString(R.string.work_close))}
            else WorkbenchButton(::confirm,enabled=!blocked && (!named || value.isNotBlank() && destination!=path)){
                Text(if(submitting)uiString(R.string.work_working) else when(action){
                    BrowserAction.Delete->uiString(R.string.work_delete)
                    BrowserAction.Forget->uiString(R.string.work_remove)
                    BrowserAction.Copy->uiString(R.string.work_copy)
                    BrowserAction.Move->uiString(R.string.work_move)
                    else->uiString(R.string.work_ok)
                })
            }
        },
        dismissButton={if(action!=BrowserAction.Info)WorkbenchButton(close,enabled=!submitting){Text(uiString(R.string.work_cancel))}})
}
