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
            expected=withContext(Dispatchers.IO){checkNotNull(files.read(path)){"文件已移动或删除"}}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){failure=e.localizedMessage ?: "无法核对当前版本，请刷新目录后重试"}
    }
    fun confirm(){
        if(blocked || submitting)return
        submitting=true
        failure=""
        scope.launch {
            try {
                withContext(Dispatchers.IO){
                    if(named)require(deviceName(value.trim()) && files.valid(destination)){"请使用有效的单个名称，不含目录分隔符"}
                    when(action){
                        BrowserAction.Create->journal.save(destination,null,byteArrayOf(),DeviceAuthor(tool="新建文件"))
                        BrowserAction.Mkdir->journal.mkdir(destination)
                        BrowserAction.Delete->if(entry?.directory==true)journal.rmdir(path)
                            else journal.save(path,checkNotNull(expected),null,DeviceAuthor(tool="删除文件"))
                        BrowserAction.Move,BrowserAction.Rename->journal.move(path,destination,checkNotNull(expected),DeviceAuthor(tool=action.title))
                        BrowserAction.Copy->{
                            val source=checkNotNull(expected)
                            check(source.contentEquals(files.read(path))){"源文件已经改变，请重新选择文件"}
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
                failure=e.localizedMessage ?: "操作失败，请检查文件状态与权限"
                touch?.play(TouchCue.Failure)
                submitting=false
            }
        }
    }
    WorkspaceDialog(onDismissRequest={if(!submitting)close()},title=action.title,
        text={Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            if(path.isNotEmpty())DetailField("位置",path.deviceLabel(roots),true)
            when(action){
                BrowserAction.Info->if(entry!=null){
                    DetailField("类型",if(entry.directory)"文件夹" else "文件")
                    if(!entry.directory && entry.size>=0)DetailField("大小",Formatter.formatFileSize(files.ws.context,entry.size)+" · "+entry.size+" B")
                    if(entry.modified>0)DetailField("修改时间",DateFormat.getDateTimeInstance().format(Date(entry.modified)))
                    DetailField("访问",when{!entry.available->"不可用";entry.writable->"可读写";else->"只读"})
                    if(entry.detail.isNotBlank())DetailField("说明",entry.detail)
                    DetailField("工作区路径",path,true)
                }
                BrowserAction.Delete->Text(if(entry?.directory==true)"仅可删除空文件夹。确认删除？" else "确认删除此文件？删除记录将保存在项目变更中。")
                BrowserAction.Forget->Text("从本项目移除此位置。已有记录会保留，后续读写和撤销需要重新授权。")
                else->{
                    if(action!=BrowserAction.Rename)DetailField("目标目录",request.parent.deviceLabel(roots),true)
                    AideInput(value,{value=it;failure=""},label=if(action==BrowserAction.Mkdir)"文件夹名称" else "文件名称",
                        enabled=!submitting && (!readFirst || expected!=null),clearable=true)
                    if(readFirst && expected==null && failure.isBlank())Text("正在核对当前版本…",style=MaterialTheme.typography.bodySmall)
                }
            }
            if(failure.isNotEmpty())Text(failure,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
        }},
        confirmButton={
            if(action==BrowserAction.Info)WorkbenchButton(close){Text("关闭")}
            else WorkbenchButton(::confirm,enabled=!blocked && (!named || value.isNotBlank() && destination!=path)){
                Text(if(submitting)"处理中…" else when(action){
                    BrowserAction.Delete->"删除"
                    BrowserAction.Forget->"移除"
                    BrowserAction.Copy->"复制"
                    BrowserAction.Move->"移动"
                    else->"确定"
                })
            }
        },
        dismissButton={if(action!=BrowserAction.Info)WorkbenchButton(close,enabled=!submitting){Text("取消")}})
}
