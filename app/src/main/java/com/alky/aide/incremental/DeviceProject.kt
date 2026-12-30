package com.alky.aide

import com.alky.aide.engine.FileScope
import com.alky.aide.engine.FileSignal
import com.alky.aide.engine.WorkEntry
import com.alky.aide.engine.WorkEvent

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.diff.HistogramDiff
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.UUID

internal const val deviceType="device"
internal const val deviceLabel="全局"
internal val Workspace.isDeviceProject get()=preferences.getString("projectType","")==deviceType

/** A global project has its own ordinary scratch directory, never a device-wide Git worktree. */
internal fun createDeviceProject(context:Context,library:SharedPreferences,label:String):String {
    val id=UUID.randomUUID().toString()
    check(context.getSharedPreferences(projectPrefs(id),0).edit().putString("projectType",deviceType)
        .putString("scheme.selection",unboundScheme).commit())
    check(library.edit().putString("label.$id",label).putString("meta.$id","全局 · 跟踪主动修改")
        .putBoolean("device.$id",true).commit())
    return id
}

internal fun switchWorkspaceMode(context:Context,library:SharedPreferences,device:Boolean):String {
    if(!device)return library.getString("last.folder",null)?.takeIf {
        library.contains("label.$it") && !library.getBoolean("device.$it",false)
    } ?: "default"
    val last=library.getString("last.device",null)
    if(last!=null && library.contains("label.$last") && library.getBoolean("device.$last",false))return last
    val names=library.all.filterKeys {it.startsWith("label.")}.values.toSet()
    val name=generateSequence(1){it+1}.map {if(it==1)"我的工作台" else "我的工作台 $it"}.first {it !in names}
    return createDeviceProject(context,library,name)
}

internal fun ByteArray.deviceText():String {
    require(size<=2*1024*1024 && !contains(0.toByte())){"编辑器支持 2 MiB 以内的 UTF-8 文本"}
    return decodeToString(throwOnInvalidSequence=true)
}

internal fun DeviceJournal.importGitHubText(directory:String,name:String,text:String):String{
    val selected=deviceWorkDirectory(directory)
    require(selected.isNotEmpty() && files.valid(selected)){"请在工作区选择要导入的目录"}
    files.local(selected)?.let {check(it.isDirectory && it.canWrite()){"目标目录不可用或只读"}}
    require(deviceName(name)){"请输入单个文件名"}
    val path="$selected/$name"
    val bytes=text.toByteArray()
    require(bytes.deviceText()==text)
    check(files.read(path)==null){"已有同名文件，请换一个名称"}
    save(path,null,bytes,DeviceAuthor(tool="从 GitHub 导入"))
    return path
}

internal fun DeviceJournal.text(path:String):String=checkNotNull(files.read(path)){"文件已删除或移动"}.deviceText()

private fun Pair<ByteArray?,ByteArray?>.compare(path:String,patch:Boolean):Pair<TurnChange,String> {
    val old=first ?: byteArrayOf()
    val new=second ?: byteArrayOf()
    val sizes="修改前 ${old.size} 字节 · 修改后 ${new.size} 字节"
    if(old.size>2097152 || new.size>2097152 || RawText.isBinary(old) || RawText.isBinary(new))
        return TurnChange(path,0,0) to sizes
    val a=RawText(old); val b=RawText(new)
    val edits=HistogramDiff().diff(RawTextComparator.DEFAULT,a,b)
    val counts=TurnChange(path,edits.sumOf {it.lengthB},edits.sumOf {it.lengthA})
    if(!patch || edits.isEmpty())return counts to sizes
    val out=ByteArrayOutputStream()
    DiffFormatter(out).use {it.format(edits,a,b)}
    return counts to out.toString("UTF-8")
}

internal fun DeviceJournal.summary(thread:String,turn:String):List<TurnChange> =
    turnSegments(thread,turn).mapNotNull {(path,ranges)->
        if(ranges.isEmpty())return@mapNotNull null
        var added=0
        var deleted=0
        for(range in ranges){
            val change=images(range.last,range.first).compare(path,false).first
            added+=change.added
            deleted+=change.deleted
        }
        TurnChange(path,added,deleted)
    }

internal fun DeviceJournal.patch(request:WorkspaceDiffRequest):String {
    if(request.event!=null)return images(request.event,request.baselineEvent).compare(request.path,true).second
    val ranges=turnSegments(requireNotNull(request.chatThread),requireNotNull(request.chatTurn))[request.path]
    require(!ranges.isNullOrEmpty()){"本轮没有修改该文件"}
    return ranges.joinToString("\n") {range->images(range.last,range.first).compare(request.path,true).second}
}

// The device dashboard and an entire storage volume are never a tool root.
// Keep unavailable locations pinned so revocation cannot redirect a pending write.
internal fun deviceWorkDirectory(location:String)=when{
    location.isBlank() || location=="primary" || ('/' !in location && location.startsWith("volume-"))->""
    else->location
}

private const val attachmentRoot="attachment"

/** A relative tool path always resolves in the location selected at dispatch.
 * Only explicitly referenced documents may be reached outside that location.
 * Retain read fingerprints to detect edits between inference and approval. */
internal class DeviceTurn(private val journal:DeviceJournal,directory:String,references:Collection<String>,
    folder:DeviceChatFolder?=null){
    private val files=journal.files
    // Never register a chat attachment as a persistent file browser root.
    // It replaces the entire turn scope, including prior editor references.
    private val tree=folder?.let {
        val uri=Uri.parse(it.uri)
        require(uri.scheme=="content" && !uri.authority.isNullOrBlank() && DocumentsContract.isTreeUri(uri)){"请选择文件夹附件"}
        DeviceFilesTree(files.ws.context.contentResolver,uri,attachmentRoot,canWrite=false)
    }
    private val source:DocumentSource=tree ?: files
    val base=if(tree!=null)attachmentRoot else deviceWorkDirectory(directory)
    private val attached=if(tree==null)references.filter {'/' in it && files.valid(it)}.toSet() else emptySet()
    private val observed=mutableMapOf<String,ByteArray>()
    private fun stamp(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)

    fun allows(path:String):Boolean{
        val inside=base.isNotEmpty() && path.startsWith("$base/")
        if(tree!=null)return inside && path.length<=4096 && path.split('/').let {it.size<=128 && it.all(::deviceName)}
        return (inside || path in attached) && files.valid(path)
    }
    private fun resolve(path:String):String{
        if(base.isEmpty() || path.isBlank() || path.startsWith('/') || path.substringBefore('/') in listOf("primary","home") ||
            (tree!=null && path.substringBefore('/')==attachmentRoot) ||
            path.startsWith("tree-") || path.startsWith("volume-"))return path
        return "$base/$path"
    }
    fun qualify(tool:String,args:JSONObject){
        if(tool in setOf("read_file","read_lines","write_file","replace_at","git_diff") || tool in WorkspaceAssets.tools){
            for(key in if(tool=="transform_media")listOf("path","output") else listOf("path"))
                (args.opt(key) as? String)?.let {args.put(key,resolve(it))}
        }
    }

    fun remember(path:String,source:String){
        if(tree==null && allows(path))observed[path]=stamp(source.toByteArray())
    }

    private fun inFolder(path:String)=base.isNotEmpty() &&
        (path==base || path.startsWith("$base/") && allows(path))

    fun scopedList(folder:String):List<WorkEntry>{
        FileScope.validate(folder,true)
        if(inFolder(folder)){
            return source.list(folder).filter {it.available && allows(it.path)}.map {it.metadata()}
        }
        // Only synthesize ancestor names for explicitly selected leaves. A
        // file selection never grants listing of the actual parent directory.
        val prefix=if(folder.isEmpty())"" else "$folder/"
        val selected=attached.filter {it.startsWith(prefix) && files.valid(it)}
        require(selected.isNotEmpty() || folder.isEmpty()){"目录不在授权范围内"}
        return selected.mapNotNull {name->
            val path=prefix+name.removePrefix(prefix).substringBefore('/')
            if(path==name)source.stat(path)?.takeUnless {it.directory}
            else WorkEntry(path,true,0,0)
        }.distinctBy {it.path}
    }
    fun scopedStat(path:String):WorkEntry?{
        FileScope.validate(path,true)
        if(path.isEmpty())return WorkEntry(path,true,0,0)
        if(inFolder(path))return source.stat(path)
        if(path in attached && allows(path))return source.stat(path)?.takeUnless {it.directory}
        if(attached.any {it.startsWith("$path/") && files.valid(it)})return WorkEntry(path,true,0,0)
        return null
    }
    // The filesystem API returns Unit. Capture only this synchronous
    // publication's verified journal IDs, never arbitrary records found by
    // timestamp or turn. Reusing a call ID for an inverse would be a duplicate.
    private val capture=ThreadLocal<MutableList<()->Unit>>()
    fun publishWithUndo(rollback:MutableList<()->Unit>,action:()->Unit) {
        check(capture.get()==null)
        capture.set(rollback)
        try { action() } finally { capture.remove() }
    }
    private fun recordUndo(id:Long,path:String,signal:FileSignal,size:Long=0) {
        if(id==0L)return
        val rollback=capture.get() ?: return
        val saved=observed[path]
        rollback.add {
            journal.undo(id)
            if(saved==null)observed.remove(path) else observed[path]=saved
            Workspaces.notify(files.ws.projectId,WorkEvent(path,signal,null,size))
        }
    }
    fun changeDirectory(path:String,create:Boolean,origin:DeviceAuthor){
        require(tree==null && base.isNotEmpty() && path.startsWith("$base/") && allows(path))
        val id=if(create)journal.mkdir(path,origin) else journal.rmdir(path,origin)
        recordUndo(id,path,if(create)FileSignal.Removed else FileSignal.Created)
    }
    fun moveFile(from:String,to:String,before:ByteArray,origin:DeviceAuthor){
        require(tree==null && allows(from) && allows(to))
        journal.move(from,to,before,origin)
        observed.remove(from)
        observed[to]=stamp(before)
    }

    fun pythonNames(folder:String):List<String>{
        if(folder.isEmpty())return attached.toList()
        require(folder==base || allows(folder)){"目录不在本轮范围内"}
        return scopedList(folder).asSequence().filterNot {it.directory}.take(65).map {it.path}.toList()
    }

    fun pythonBytes(path:String):ByteArray?{
        require(allows(path)){"文件不在本轮范围内"}
        val bytes=source.read(path)
        if(tree!=null)return bytes
        observed[path]?.let {check(bytes!=null && it.contentEquals(stamp(bytes))){"文件在读取后已变化"}}
        if(bytes!=null)observed[path]=stamp(bytes)
        return bytes
    }
    fun pythonWrite(path:String,before:ByteArray?,after:ByteArray?,author:DeviceAuthor){
        require(tree==null && allows(path)){"目标只读或超出本轮范围"}
        val id=journal.save(path,before,after,author)
        recordUndo(id,path,when {
            before==null->FileSignal.Removed
            after==null->FileSignal.Created
            else->FileSignal.Modified
        },before?.size?.toLong() ?: 0L)
        if(after==null)observed.remove(path) else observed[path]=stamp(after)
    }
    fun before(path:String):String?{
        require(tree==null){"文件夹附件只读"}
        require(allows(path)){"请在文件页进入目标目录，或添加对应文件"}
        val bytes=files.read(path)
        observed[path]?.let {check(bytes!=null && it.contentEquals(stamp(bytes))){"文件在本轮读取后被修改，请重新读取再操作"}}
        return bytes?.deviceText()
    }

    fun write(path:String,before:String?,after:String,author:DeviceAuthor){
        require(tree==null){"文件夹附件只读"}
        require(allows(path)){"文件不在当前授权范围内"}
        val bytes=after.toByteArray()
        require(bytes.size<=2*1024*1024 && bytes.deviceText()==after){"文件内容不是可编辑文本"}
        journal.save(path,before?.toByteArray(),bytes,author)
        observed[path]=stamp(bytes)
    }

    fun names():List<String>{
        if(base.isEmpty())return attached.filter(::allows)
        return scopedList(base).filterNot {it.directory}.map {it.path}
    }
    private fun readText(path:String):String{
        require(allows(path)){"请先在文件页进入目标目录或附加文件"}
        return checkNotNull(source.read(path)){"文件已删除或移动"}.deviceText()
    }
    fun inspect(name:String,args:JSONObject,local:Boolean):String {
        if(name=="list_files")return names().joinToString("\n",limit=1200,truncated="…"){if(local)it.substringAfterLast('/') else it}.take(32000)
        require(tree==null || name=="read_file" || name=="read_lines"){"文件夹附件仅支持列出、读取和搜索"}
        if(name=="git_status")return journal.net().filter {allows(it.path)}.joinToString("\n") {it.kind+" "+it.path}.ifEmpty {"当前目录暂无项目修改"}
        val path=args.getString("path")
        if(name=="git_diff"){
            require(allows(path)){"请先在文件页进入目标目录或附加文件"}
            val event=journal.net().firstOrNull {it.path==path && !it.directory} ?: return "暂无变更"
            return journal.patch(WorkspaceDiffRequest(path,"净变更",event=event.id,baselineEvent=event.baselineEvent)).take(24000)
        }
        val text=readText(path)
        remember(path,text)
        if(name=="read_file")return text.take(64000)
        val start=args.getInt("start");val count=args.getInt("count")
        require(name=="read_lines" && start>0 && count in 1..200)
        return text.lineSequence().drop(start-1).take(count).mapIndexed {i,line->"${i+start}  "+line.take(2000)}
            .joinToString("\n").take(32000)
    }

    fun search(query:String,policy:ToolReviewPolicy=ToolReviewPolicy()):List<SourceIssue>{
        require(query.isNotBlank())
        val hits=mutableListOf<SourceIssue>()
        for(path in names().take(200)){
            if(!policy.allowsBulkRead(path))continue
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            val text=runCatching {readText(path)}.getOrNull() ?: continue
            val found=findInText(path,text,query,60-hits.size)
            if(found.isNotEmpty()){remember(path,text);hits+=found}
            if(hits.size>=60)break
        }
        return hits
    }

    // Media tools work on temporary private inputs. Only a validated final
    // output is published, through the exact same journal as text changes.
    fun media(name:String,args:JSONObject,author:DeviceAuthor):String {
        require(tree==null){"文件夹附件只读"}
        val ws=files.ws
        val path=args.getString("path")
        require(allows(path))
        val work=Files.createTempDirectory(ws.context.cacheDir.toPath(),"device-media-").toFile()
        try {
            val copy=JSONObject(args.toString())
            if(name!="create_document"){
                val source=checkNotNull(files.read(path)){"源文件已不存在"}
                val temp="input."+path.substringAfterLast('.',"")
                require(!temp.contains('/'))
                work.resolve(temp).writeBytes(source)
                copy.put("path",temp)
            }
            val output=if(name=="transform_media")args.getString("output") else path
            require(allows(output))
            val staged="result."+output.substringAfterLast('.',"")
            require(!staged.contains('/'))
            if(name!="inspect_asset")copy.put(if(name=="create_document")"path" else "output",staged)
            val detail=WorkspaceAssets.execute(ws,name,copy,work)
            if(name=="inspect_asset")return detail.replaceFirst(copy.getString("path"),path)
            val result=work.resolve(staged)
            require(result.length() in 1..8388608L){"全局项目只记录 8 MiB 以内的文件"}
            journal.save(output,null,result.readBytes(),author)
            return detail.substringBefore('\n').replaceFirst(staged,output)
        }finally {work.deleteRecursively()}
    }
}
