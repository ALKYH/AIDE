package com.alky.aide

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import kotlinx.coroutines.*
import java.io.File
import kotlin.concurrent.read

internal data class ProjectEntry(val path:String,val directory:Boolean)
private val entryOrder=compareByDescending<ProjectEntry> {it.directory}
    .thenBy(String.CASE_INSENSITIVE_ORDER){it.path}.thenBy {it.path}

internal fun projectAncestors(path:String):List<String> = buildList {
    var slash=path.indexOf('/')
    while(slash>=0){
        add(path.substring(0,slash))
        slash=path.indexOf('/',slash+1)
    }
}

// Only opened branches are read. Keep the previous snapshot on screen until the
// entire next layout is ready, including the tree connectors and workspace badges.
internal class ProjectRows(
    val children:Map<String,List<ProjectEntry>>,
    val entries:List<ProjectEntry>,
    val last:Set<String>,
    val errors:Map<String,String>
){
    val folders=entries.asSequence().filter {it.directory}.mapTo(hashSetOf()){it.path}
    private val positions=entries.withIndex().associate {it.value.path to it.index}
    fun indexOf(path:String)=positions[path] ?: -1
}

// Flattened descendants form a contiguous run. During a fold keep at most
// one viewport of them, so even a huge branch never measures thousands of
// zero-height children in the lazy list.
internal class FoldingEntries(rows:ProjectRows,path:String,limit:Int):AbstractList<ProjectEntry>() {
    private val source=rows.entries
    val first=rows.indexOf(path)+1
    private val end:Int
    init {
        val prefix="$path/"
        var lo=first
        var hi=if(first==0)0 else source.size
        while(lo<hi){
            val mid=lo+(hi-lo)/2
            if(source[mid].path.startsWith(prefix))lo=mid+1 else hi=mid
        }
        end=lo
    }
    val count=(end-first).coerceAtMost(limit)
    private val skipped=end-first-count
    override val size=source.size-skipped
    override fun get(index:Int)=source[if(index<first+count)index else index+skipped]
}

internal suspend fun readProjectRows(expanded:Set<String>,cached:ProjectRows?=null,
    readLevel:(String)->List<ProjectEntry>):ProjectRows {
    val context=currentCoroutineContext()
    val rows=ArrayList<ProjectEntry>()
    val children=mutableMapOf<String,List<ProjectEntry>>()
    val last=mutableSetOf<String>()
    val errors=mutableMapOf<String,String>()
    val pending=ArrayDeque<ProjectEntry>()
    fun descend(path:String){
        context.ensureActive()
        val level=cached?.children?.get(path) ?: try {
            readLevel(path).sortedWith(entryOrder)
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            if(path.isEmpty())throw e
            errors[path]=e.localizedMessage ?: "无法读取目录"
            return
        }
        children[path]=level
        if(level.isNotEmpty())last.add(level.last().path)
        for(i in level.indices.reversed())pending.addLast(level[i])
    }
    descend("")
    while(pending.isNotEmpty()){
        if(rows.size%128==0)context.ensureActive()
        val row=pending.removeLast()
        rows+=row
        if(row.directory && row.path in expanded)descend(row.path)
    }
    return ProjectRows(children,rows,last,errors)
}

private fun Workspace.readTreeLevel(path:String):List<ProjectEntry> = checkoutLock.read {
    val folder=if(path.isEmpty())root else file(path)
    require(path.isEmpty() || folder==File(root.canonicalFile,path)){"目录位置已改变"}
    val files=folder.listFiles() ?: error("目录已移动或无法读取")
    val prefix=if(path.isEmpty())"" else "$path/"
    files.mapNotNull {if(it.isWorkspaceEntry())ProjectEntry(prefix+it.name,it.isDirectory) else null}
}

internal class ProjectTreeState {
    var expanded by mutableStateOf<Set<String>>(emptySet())
        private set
    var rows by mutableStateOf<ProjectRows?>(null,referentialEqualityPolicy())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var refresh by mutableIntStateOf(0)
        private set
    var anchor=""
    var focus by mutableStateOf<String?>(null)
    var git by mutableStateOf<GitWorkingTree?>(null,referentialEqualityPolicy())
        private set
    var marks by mutableStateOf<Map<String,GitChange>>(emptyMap(),referentialEqualityPolicy())
        private set
    var gitError by mutableStateOf<String?>(null)
        private set
    private var gitVersion=-1
    private var gitRefresh=-1
    private var checkedAt=0L

    suspend fun loadGit(ws:Workspace,revision:Int,required:Boolean){
        val now=android.os.SystemClock.elapsedRealtime()
        if(git!=null && gitVersion==revision && gitRefresh==refresh && now-checkedAt<1800)return
        gitError=null
        try{
            val (tree,changes)=withContext(Dispatchers.IO){
                val result=if(required || ws.isRepository || File(ws.projectDir,"history.git").exists())
                    ProjectGit(ws).workingTree() else null
                result to result?.changes.orEmpty().associateBy {it.path}
            }
            git=tree
            marks=changes
            checkedAt=now
            gitRefresh=refresh
            gitVersion=revision
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            git=null;marks=emptyMap()
            gitError=e.localizedMessage ?: "读取变更失败"
        }
    }

    private var document:String?=null
    private var version=-1
    private var loadedRefresh=-1
    private var readAt=0L
    private var loadedBranches:Set<String>?=null

    fun follow(file:String,directory:String){
        if(document==file)return
        document=file
        val target=file.ifEmpty {directory}
        if(target.isEmpty())return
        expanded=expanded+projectAncestors(target)+if(file.isBlank())setOf(target) else emptySet()
        anchor=""
        focus=target
    }
    fun toggle(path:String):String {
        val close=path in expanded
        expanded=if(close)expanded-path else expanded+path
        focus=null
        return if(close)path.substringBeforeLast('/',"") else path
    }
    fun reveal(directory:String){
        if(directory.isNotEmpty())expanded=expanded+projectAncestors(directory)+directory
        focus=directory
    }
    fun collapse(){
        expanded=emptySet()
        focus=""
    }
    fun changed(old:String?,next:String?){
        if(old!=null)expanded=expanded.mapNotNullTo(mutableSetOf()){path->
            if(path==old || path.startsWith("$old/"))next?.plus(path.removePrefix(old)) else path
        }
        refresh++
    }

    suspend fun load(ws:Workspace,revision:Int,branches:Set<String>){
        val now=android.os.SystemClock.elapsedRealtime()
        // A toggle needs only the newly exposed branches, even after a long pause.
        // Recheck visible levels when the user returns to the browser or requests a refresh.
        val current=version==revision && refresh==loadedRefresh && error==null &&
            (loadedBranches!=branches || now-readAt<2_000)
        if(current && loadedBranches==branches && rows!=null)return
        val cached=rows.takeIf {current}
        try{
            val result=withContext(Dispatchers.IO){readProjectRows(branches,cached,ws::readTreeLevel)}
            if(branches!=expanded)return
            rows=result
            error=null
            loadedBranches=branches
            version=revision
            loadedRefresh=refresh
            if(!current)readAt=now
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage ?: "无法读取项目文件"}
    }

    companion object {
        // Never put file lists, Git state or source text into saved instance state.
        val Saver=listSaver<ProjectTreeState,String>(
            save={listOf(it.document.orEmpty(),it.anchor)+it.expanded.toList().takeLast(96)},
            restore={stored->ProjectTreeState().apply {
                document=stored[0].ifBlank {null}
                anchor=stored[1]
                expanded=stored.drop(2).toSet()
            }})
    }
}

// Cancel superseded searches before walking more directories.
internal suspend fun Workspace.findProjectFiles(query:String):List<ProjectEntry> = withContext(Dispatchers.IO){
    val context=currentCoroutineContext()
    entries().onEach {context.ensureActive()}.filter {it.isFile}
        .map {it.relativeTo(root).invariantSeparatorsPath}
        .filter {it.contains(query,true)}.map {ProjectEntry(it,false)}.toList().sortedWith(entryOrder)
}
