package com.alky.aide

import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** One instance for one turn. Foreground and scheduled calls share version checks and receipts. */
internal class FileToolSession(
    private val ws:Workspace,private val device:DeviceTurn?,private val snapshots:TurnSnapshots,
    private val selected:Map<String,java.io.File> = emptyMap()
){
    private var fact:ArtifactFact?=null
    fun takeFact():ArtifactFact?=fact.also {fact=null}
    private val seen=ConcurrentHashMap<String,String>()
    // Both modes enter here only after argument-level approval and workspace checks.
    suspend fun runApproved(name:String,args:JSONObject,author:DeviceAuthor,local:Boolean,policy:()->ToolReviewPolicy):String=when(name){
        "terminal_command" -> ws.runShellTool(args)
        "read_test_results" -> ws.preferences.getString("repoTestResult","该项目尚无测试结果").orEmpty()
        inspectApkTool -> runInterruptible(Dispatchers.IO){ws.inspectApk(args,selected){fact=it}}
        "search_source" -> {
            val query=args.getString("query")
            val review=policy()
            val hits=if(device!=null)runInterruptible(Dispatchers.IO){device.search(query,review)}
                else ws.searchSource(query,60,review)
            hits.joinToString("\n"){it.path+":"+it.line+":"+it.column+"  "+it.message}.ifEmpty {"没有匹配的源码"}
        }
        in WorkspaceAssets.tools->media(name,args,author)
        in sharedInspectionTools->inspect(name,args,local)
        else->error("工具类型不匹配")
    }
    suspend fun inspect(name:String,args:JSONObject,local:Boolean):String=runInterruptible(Dispatchers.IO) {
        if(device!=null)return@runInterruptible device.inspect(name,args,local)
        if(name!="read_file" && name!="read_lines")return@runInterruptible ws.inspectTool(name,args)
        val path=args.getString("path")
        val source=WorkspaceFiles(ws).text(path)
        val result=if(name=="read_file")source.take(64000) else {
            val start=args.getInt("start")
            val count=args.getInt("count")
            require(start>0 && count in 1..200){"起始行从 1 开始，每次最多读取 200 行"}
            source.lineSequence().drop(start-1).take(count)
                .mapIndexed {i,line->"${start+i}  ${line.take(2000)}"}.joinToString("\n").take(32000)
        }
        seen[path]=chatDigest(source)
        result
    }
    suspend fun edit(name:String,args:JSONObject,author:DeviceAuthor,sample:Boolean,
        flush:()->Unit={},changed:(String,String)->Unit={_,_->},approve:suspend (String)->Boolean):String {
        validateEdit(name,args)
        val path=args.getString("path")
        flush()
        val before=withContext(Dispatchers.IO){
            if(device!=null)device.before(path) else if(ws.file(path).exists())ws.readSource(path) else null
        }
        seen[path]?.let {check(before!=null && chatDigest(before)==it){"文件在读取后已变化，请重新读取"}}
        if(sample)check(before==null && reportPath.matches(path)){"示例只允许新建进度报告，请选择未使用的报告文件名"}
        val change=if(name=="replace_at")withContext(Dispatchers.Default){sourceReplacement(requireNotNull(before){"文件不存在"},args)} else null
        val next=change?.text ?: args.getString("content")
        val header=change?.let {"实际位置 · 第 ${it.line} 行第 ${it.column} 列\n"}.orEmpty()
        requireApproval(approve(header+reviewChange(path,before,next)))
        flush()
        if(before==next)return "内容相同，文件未变化"
        withContext(Dispatchers.IO) {
            ensureActive()
            WorkspaceFiles(ws,device,author,snapshots).commitText(path,before,next)
            seen[path]=chatDigest(next)
        }
        changed(path,next)
        return if(change==null)"已保存 $path" else "已修改 $path · 第 "+change.line+" 行第 "+change.column+" 列"
    }
    suspend fun media(name:String,args:JSONObject,author:DeviceAuthor)=runInterruptible(Dispatchers.IO){
        if(device==null)WorkspaceAssets.execute(ws,name,args,publisher=WorkspaceFiles(ws,null,author,snapshots))
        else device.media(name,args,author).also {
            if(name!="inspect_asset"){
                val path=args.getString(if(name=="transform_media")"output" else "path")
                WorkspaceFiles(ws,device,author,snapshots).created(path,device.scopedStat(path)?.size ?: 0)
            }
        }
    }
}

internal suspend fun Workspace.runShellTool(args:JSONObject):String {
    val settings=context.getSharedPreferences("studio",0)
    check(settings.getString("execution.terminal","off")=="on" && TermuxRuntime.installed(context)){
        "请在设置中部署并启用内置 Bash"
    }
    return TermuxRuntime.execute(this,args.getString("command"))
}

internal val sharedInspectionTools=setOf("list_files","read_file","read_lines","git_status","git_diff","list_artifacts",
    "search_source","read_test_results",inspectApkTool,"terminal_command")
