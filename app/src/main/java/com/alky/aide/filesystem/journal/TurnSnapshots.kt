package com.alky.aide

import org.eclipse.jgit.diff.HistogramDiff
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheEditor
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.lib.*
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File
import java.util.UUID
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardCopyOption

internal data class TurnChange(val path:String,val added:Int,val deleted:Int)

/** One private Git ref per chat turn. Only writes made by that turn enter its tree. */
internal class TurnSnapshots(private val directory:File,private val resolve:(String)->File) {
    private fun ref(thread:String,id:String):String {
        require(thread=="first" || UUID.fromString(thread).toString()==thread)
        return "refs/turns/$thread/${UUID.fromString(id)}"
    }
    private fun <T> repository(block:(Repository)->T):T {
        val repo=FileRepositoryBuilder().setGitDir(directory).setBare().build()
        return repo.use { if(!it.objectDatabase.exists())it.create(true);block(it) }
    }
    private fun entries(repo:Repository,commit:ObjectId?):MutableMap<String,ObjectId> {
        val files=mutableMapOf<String,ObjectId>()
        if(commit!=null) RevWalk(repo).use {walk->
            TreeWalk(repo).use { tree->
                tree.addTree(walk.parseCommit(commit).tree);tree.isRecursive=true
                while(tree.next())files[tree.pathString]=tree.getObjectId(0)
            }
        }
        return files
    }
    private fun commit(repo:Repository,ref:String,old:ObjectId?,files:Map<String,ObjectId>,ins:ObjectInserter){
        val cache=DirCache.newInCore()
        val editor=cache.editor()
        files.forEach { (name,blob)->editor.add(object:DirCacheEditor.PathEdit(name){
            override fun apply(entry:DirCacheEntry){entry.fileMode=FileMode.REGULAR_FILE;entry.setObjectId(blob)}
        }) }
        editor.finish()
        val identity=PersonIdent("AIDE","chat@aide.local")
        val change=CommitBuilder().apply {
            setTreeId(cache.writeTree(ins));if(old!=null)setParentId(old)
            author=identity;committer=identity;message="Workspace turn"
        }
        val head=ins.insert(change);ins.flush()
        val update=repo.updateRef(ref)
        update.setExpectedOldObjectId(old ?: ObjectId.zeroId());update.setNewObjectId(head)
        check(update.update() in setOf(RefUpdate.Result.NEW,RefUpdate.Result.FAST_FORWARD,RefUpdate.Result.NO_CHANGE)){"对话快照已变化，请重试"}
    }
    @Synchronized fun begin(thread:String,id:String)=repository { repo->
        val name=ref(thread,id)
        if(repo.resolve(name)==null)repo.newObjectInserter().use {commit(repo,name,null,emptyMap(),it)}
    }
    fun write(thread:String,id:String,path:String,expected:String?,next:String,save:()->Unit)=
        writeBytes(thread,id,path,expected?.toByteArray(),next.toByteArray(),"",save=save)

    private fun prefix(call:String)=if(call.isBlank())"" else "calls/"+UUID.nameUUIDFromBytes(call.toByteArray())+"/"

    @Synchronized fun writeBytes(thread:String,id:String,path:String,expected:ByteArray?,next:ByteArray?,call:String,asset:File?=null,save:()->Unit)=repository {repo->
        val target=resolve(path)
        check(!target.exists() || target.isFile){"路径已变化"}
        val name=ref(thread,id)
        val old=requireNotNull(repo.resolve(name))
        val files=entries(repo,old)
        repo.newObjectInserter().use {ins->
            val before=expected?.let {ins.insert(Constants.OBJ_BLOB,it)}
            val actual=if(target.isFile)target.inputStream().use {ObjectInserter.Formatter().use {fmt->fmt.idFor(Constants.OBJ_BLOB,target.length(),it)}} else null
            check(actual==before){"文件在执行前已变化，请重新读取"}
            val after=asset?.let {f->f.inputStream().use {ins.insert(Constants.OBJ_BLOB,f.length(),it)}} ?: next?.let {ins.insert(Constants.OBJ_BLOB,it)}
            if(before==after)return@use
            for(group in listOf("",prefix(call)).distinct()){
                val start=group+"before/$path"
                val end=group+"after/$path"
                if(start in files || end in files)check(files[end]==before){"本轮操作期间文件已被其他编辑修改"}
                else if(before!=null)files[start]=before
                if(after==null)files.remove(end) else files[end]=after
            }
            commit(repo,name,old,files,ins)
            try{save()}catch(failure:Throwable){
                // Do not leave a failed write in the turn's undo set.
                runCatching {commit(repo,name,repo.resolve(name),entries(repo,old),ins)}.onFailure(failure::addSuppressed)
                throw failure
            }
        }
    }
    // Track empty directories explicitly. A blob stores the path so parent and
    // child records never collide as a Git tree and file with the same name.
    private fun dirKey(path:String)=UUID.nameUUIDFromBytes(path.toByteArray()).toString()
    private fun patchDir(files:MutableMap<String,ObjectId>,group:String,path:String,create:Boolean,blob:ObjectId){
        val suffix=dirKey(path)
        val add=group+"mkdir/"+suffix
        val remove=group+"rmdir/"+suffix
        val key=if(create)add else remove
        check(key !in files){"目录在操作期间已变化"}
        if(files.remove(if(create)remove else add)==null)files[key]=blob
    }
    @Synchronized fun directory(thread:String,id:String,path:String,create:Boolean,call:String,save:()->Unit)=repository {repo->
        val name=ref(thread,id)
        val old=requireNotNull(repo.resolve(name))
        val files=entries(repo,old)
        repo.newObjectInserter().use {ins->
            val blob=ins.insert(Constants.OBJ_BLOB,path.toByteArray())
            for(group in listOf("",prefix(call)).distinct())patchDir(files,group,path,create,blob)
            commit(repo,name,old,files,ins)
            try{save()}catch(failure:Throwable){
                runCatching {commit(repo,name,repo.resolve(name),entries(repo,old),ins)}.onFailure(failure::addSuppressed)
                throw failure
            }
        }
    }

    // Commits are immutable. Retain counts only, never file text or edit lists.
    private val summaries=object:LinkedHashMap<ObjectId,List<TurnChange>>(48,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<ObjectId,List<TurnChange>>)=size>48
    }
    private fun images(repo:Repository,files:Map<String,ObjectId>,path:String):Pair<RawText,RawText>{
        fun text(key:String)=RawText(files[key]?.let {repo.open(it).bytes} ?: byteArrayOf())
        require("after/$path" in files || "before/$path" in files) {"本轮没有修改该文件"}
        return text("before/$path") to text("after/$path")
    }
    private fun edits(before:RawText,after:RawText)=HistogramDiff().diff(RawTextComparator.DEFAULT,before,after)

    @Synchronized fun changes(thread:String,id:String):List<TurnChange> = repository {repo->
        val head=requireNotNull(repo.resolve(ref(thread,id))){"未找到本轮快照"}
        summaries[head]?.let {return@repository it}
        val files=entries(repo,head)
        paths(files).asSequence()
            .filter {files["before/$it"]!=files["after/$it"]}.sorted().map {path->
                if(binary(repo,files,path))return@map TurnChange(path,0,0)
                val (before,after)=images(repo,files,path)
                val diff=edits(before,after)
                TurnChange(path,diff.sumOf {it.lengthB},diff.sumOf {it.lengthA})
            }.toList().also {summaries[head]=it}
    }

    @Synchronized fun diff(thread:String,id:String,path:String):String = repository { repo ->
        val files=entries(repo,repo.resolve(ref(thread,id)))
        val original=if("before/$path" in files)"a/$path" else "/dev/null"
        val result=if("after/$path" in files)"b/$path" else "/dev/null"
        val header="--- $original\n+++ $result\n"
        if(binary(repo,files,path))return@repository header+"二进制文件或文件超过 2 MiB，已保留快照。"
        val (before,after)=images(repo,files,path)
        val edits=edits(before,after)
        val out=java.io.ByteArrayOutputStream()
        org.eclipse.jgit.diff.DiffFormatter(out).use { it.format(edits,before,after) }
        header+out.toString("UTF-8")
    }

    private fun binary(repo:Repository,files:Map<String,ObjectId>,path:String)=listOf("before/","after/").any {kind->
        val id=files[kind+path] ?: return@any false
        val blob=repo.open(id)
        blob.size>2*1024*1024 || blob.openStream().use {RawText.isBinary(it)}
    }
    private fun paths(files:Map<String,ObjectId>)=files.keys.filter {it.startsWith("after/") || it.startsWith("before/")}
        .map {it.substringAfter('/')}.distinct()

    fun undo(thread:String,id:String)=undoGroup(thread,listOf(id))

    // Newest first. Resolve every intermediate version in memory before touching the checkout.
    @Synchronized fun undoGroup(thread:String,ids:List<String>,call:String=""):Int=repository {repo->
        val observed=mutableMapOf<String,ObjectId?>()
        fun current(path:String):ObjectId?{
            val file=resolve(path)
            check(!Files.isSymbolicLink(file.toPath()) && (!file.exists() || file.isFile)){"路径已改变：$path"}
            return if(file.isFile)file.inputStream().use {ObjectInserter.Formatter().use {fmt->fmt.idFor(Constants.OBJ_BLOB,file.length(),it)}} else null
        }
        val pending=mutableMapOf<String,ObjectId?>()
        val dirs=mutableMapOf<String,Boolean>()
        val key=prefix(call)
        val applied=mutableListOf<()->Unit>()
        val rewrite=mutableListOf<()->Unit>()
        for(id in ids.distinct()){
            val name=ref(thread,id)
            val head=repo.resolve(name) ?: continue
            val tree=entries(repo,head)
            val files=tree.filterKeys {it.startsWith(key)}.mapKeys {it.key.removePrefix(key)}
            for(path in paths(files)){
                val before=files["before/$path"]
                if(before==files["after/$path"])continue // Includes failed publications compensated by this call.
                val live=if(path in pending)pending[path] else current(path).also {observed[path]=it}
                if(live==before)continue
                check(live==files["after/$path"]){"$path 在本轮之后又有修改，已保留当前内容"}
                pending[path]=before
                if(key.isNotEmpty()){
                    check(tree["after/$path"]==live){"请先撤销之后的调用"}
                    if(before==null)tree.remove("after/$path") else tree["after/$path"]=before
                }
            }
            for((kind,blob) in files){
                if(!kind.startsWith("mkdir/") && !kind.startsWith("rmdir/"))continue
                val path=repo.open(blob).getBytes(8192).decodeToString()
                val restore=kind.startsWith("rmdir/")
                val dir=resolve(path)
                check(!dir.exists() || dir.isDirectory){"$path 已不再是目录"}
                if((dirs[path] ?: dir.isDirectory)==restore)continue
                dirs[path]=restore
                if(key.isNotEmpty())patchDir(tree,"",path,restore,blob)
            }
            if(key.isNotEmpty()){
                // The aggregate turn must now describe the remaining edits, so a later
                // whole-turn undo can still verify the expected final image.
                tree.keys.removeAll {it.startsWith(key)}
                rewrite.add {repo.newObjectInserter().use {commit(repo,name,head,tree,it)}}
            }
        }
        fun identity(dir:File):BasicFileAttributes {
            val info=Files.readAttributes(dir.toPath(),BasicFileAttributes::class.java,NOFOLLOW_LINKS)
            check(info.isDirectory){"目录已被替换："+dir.name}
            return info
        }
        fun removeExact(dir:File,expected:BasicFileAttributes){
            val now=identity(dir)
            check(now.fileKey()==expected.fileKey() && (now.fileKey()!=null || now.creationTime()==expected.creationTime())){"目录在撤销时发生变化："+dir.name}
            Files.delete(dir.toPath())
        }
        val checkedDirs=mutableMapOf<String,BasicFileAttributes>()
        val remove=dirs.filterValues {!it}.keys.sortedByDescending {it.length}
        for(path in remove){
            val dir=resolve(path)
            if(!dir.exists())continue
            checkedDirs[path]=identity(dir)
            val children=checkNotNull(dir.list()){"无法验证目录 $path"}
            check(children.all {child->
                val full="$path/$child"
                dirs[full]==false || full in pending && pending[full]==null
            }){"$path 包含其他文件，无法安全撤销"}
        }
        fun restoreFile(path:String,expected:ObjectId?,original:ObjectId?){
            val target=resolve(path)
            fun verify(){
                check(resolve(path)==target && current(path)==expected){"$path 在撤销期间发生变化"}
            }
            if(original==null){
                verify()
                if(expected!=null)Files.delete(target.toPath())
            }else{
                target.parentFile!!.mkdirs()
                val temp=File.createTempFile(".aide-undo-",null,target.parentFile)
                try {
                    temp.outputStream().use {repo.open(original).copyTo(it)}
                    temp.setExecutable(target.canExecute(),true)
                    verify()
                    if(expected==null)Files.move(temp.toPath(),target.toPath())
                    else Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                } finally {temp.delete()}
            }
        }
        try{
            for(path in dirs.filterValues {it}.keys.sortedBy {it.length}){
                val dir=resolve(path)
                if(!dir.exists()){
                    Files.createDirectory(dir.toPath())
                    val created=identity(dir)
                    applied.add {removeExact(dir,created)}
                }
            }
            for((path,original) in pending){
                if(original==observed[path])continue
                restoreFile(path,observed[path],original)
                applied.add {restoreFile(path,original,observed[path])}
            }
            for(path in remove){
                val dir=resolve(path)
                val checked=checkedDirs[path] ?: continue
                removeExact(dir,checked)
                applied.add {Files.createDirectory(dir.toPath())}
            }
            rewrite.forEach {it()}
        }catch(failure:Throwable){
            for(revert in applied.asReversed())runCatching(revert).onFailure(failure::addSuppressed)
            throw failure
        }
        applied.size
    }
}
