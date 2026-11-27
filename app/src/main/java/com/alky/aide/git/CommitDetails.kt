package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.util.io.DisabledOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import top.yukonga.miuix.kmp.basic.BasicComponent

private data class CommitFile(val path:String,val label:String,val from:String?)
private data class CommitInfo(val message:String,val author:String,val committer:String,val references:List<String>,val files:List<CommitFile>)

private fun PersonIdent.signature():String {
    val date=SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z",Locale.getDefault()).apply {timeZone=this@signature.timeZone}
    return "$name <$emailAddress>\n"+date.format(getWhen())
}

private fun ProjectGit.inspect(node:GitNode)=useRepo {git->
    val repo=git.repository
    RevWalk(repo).use {walk->
        val commit=walk.parseCommit(ObjectId.fromString(node.id))
        val parent=commit.parents.firstOrNull()?.let {walk.parseCommit(it)}
        val refs=repo.refDatabase.getRefsByPrefix("refs/").filter {
            val peeled=repo.refDatabase.peel(it)
            (peeled.peeledObjectId ?: peeled.objectId)==commit.id
        }.map {Repository.shortenRefName(it.name)}.sorted()
        val files=DiffFormatter(DisabledOutputStream.INSTANCE).use {fmt->
            fmt.setRepository(repo)
            fmt.setDetectRenames(true)
            fmt.scan(parent?.tree,commit.tree).map {e->
                val label=when(e.changeType){
                    DiffEntry.ChangeType.ADD->"新增"
                    DiffEntry.ChangeType.DELETE->"删除"
                    DiffEntry.ChangeType.MODIFY->"修改"
                    DiffEntry.ChangeType.RENAME->"重命名"
                    else->"复制"
                }
                CommitFile(if(e.changeType==DiffEntry.ChangeType.DELETE)e.oldPath else e.newPath,label,e.oldPath.takeIf {e.changeType==DiffEntry.ChangeType.RENAME || e.changeType==DiffEntry.ChangeType.COPY})
            }
        }
        CommitInfo(commit.fullMessage.trimEnd(),commit.authorIdent.signature(),commit.committerIdent.signature(),refs,files)
    }
}

@Composable internal fun DetailField(label:String,value:String,mono:Boolean=false){
    Column(Modifier.fillMaxWidth().padding(vertical=4.dp)){
        Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {Text(value,style=MaterialTheme.typography.bodyMedium,fontFamily=if(mono)FontFamily.Monospace else null)}
    }
}

@Composable internal fun CommitDetails(git:ProjectGit,node:GitNode,openDiff:(WorkspaceDiffRequest)->Unit,close:()->Unit){
    var info by remember(node.id){mutableStateOf<CommitInfo?>(null)}
    var failure by remember(node.id){mutableStateOf<String?>(null)}
    val lifecycle=LocalDialogVisibility.current
    LaunchedEffect(node.id){
        try{info=withContext(Dispatchers.IO){git.inspect(node)}}
        catch(e:CancellationException){throw e}
        catch(e:Exception){failure=e.localizedMessage ?: "读取提交失败"}
    }
    WorkspaceDialog(onDismissRequest=close,title="提交详情",text={
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=520.dp)){
            item {DetailField("提交说明",info?.message ?: node.title)}
            item {DetailField("提交 SHA",node.id,true)}
            val data=info
            if(data==null)item {Text(failure ?: "正在读取提交…")}
            else{
                item {DetailField("作者",data.author);DetailField("提交者",data.committer)}
                if(data.references.isNotEmpty())item {DetailField("引用",data.references.joinToString(" · "))}
                item {DetailField("父提交",node.parents.joinToString("\n").ifEmpty {"初始提交"},true)}
                item {Text("变更文件 · "+data.files.size,Modifier.padding(vertical=8.dp),style=MaterialTheme.typography.titleSmall)
                    if(node.parents.size>1)Text("与第一父提交比较",style=MaterialTheme.typography.bodySmall)}
                items(data.files,key={it.path}){file->
                    BasicComponent(title=file.path,summary=file.from?.let {"原路径 · $it"} ?: file.label,onClick={
                        val navigate={openDiff(WorkspaceDiffRequest(file.path,"提交",node.id,indexFrom=file.from))}
                        if(lifecycle!=null)lifecycle.afterExit(navigate) else navigate()
                        close()
                    },endActions={GitStatusMark(file.label);Glyph("right",16)})
                }
            }
        }
    },confirmButton={WorkbenchButton(close){Text("关闭")}})
}
