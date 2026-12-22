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
    @Synchronized fun write(thread:String,id:String,path:String,expected:String?,next:String,save:()->Unit)=repository {repo->
        val target=resolve(path)
        check((if(target.isFile)target.readText() else null)==expected){"文件在执行前已变化，请重新读取"}
        if(next!=expected){
            val name=ref(thread,id);val old=requireNotNull(repo.resolve(name))
            val files=entries(repo,old)
            repo.newObjectInserter().use {ins->
                val before=expected?.let {ins.insert(Constants.OBJ_BLOB,it.toByteArray())}
                if("after/$path" in files)check(before==files["after/$path"]){"本轮操作期间文件已被其他编辑修改"}
                else if(before!=null)files["before/$path"]=before
                files["after/$path"]=ins.insert(Constants.OBJ_BLOB,next.toByteArray())
                commit(repo,name,old,files,ins)
            }
        }
        save()
    }
    // Commits are immutable. Retain counts only, never file text or edit lists.
    private val summaries=object:LinkedHashMap<ObjectId,List<TurnChange>>(48,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<ObjectId,List<TurnChange>>)=size>48
    }
    private fun images(repo:Repository,files:Map<String,ObjectId>,path:String):Pair<RawText,RawText>{
        fun text(key:String)=RawText(files[key]?.let {repo.open(it).bytes} ?: byteArrayOf())
        require("after/$path" in files) {"本轮没有修改该文件"}
        return text("before/$path") to text("after/$path")
    }
    private fun edits(before:RawText,after:RawText)=HistogramDiff().diff(RawTextComparator.DEFAULT,before,after)

    @Synchronized fun changes(thread:String,id:String):List<TurnChange> = repository {repo->
        val head=requireNotNull(repo.resolve(ref(thread,id))){"未找到本轮快照"}
        summaries[head]?.let {return@repository it}
        val files=entries(repo,head)
        files.keys.asSequence().filter {it.startsWith("after/")}.map {it.removePrefix("after/")}
            .filter {files["before/$it"]!=files["after/$it"]}.sorted().map {path->
                val (before,after)=images(repo,files,path)
                val diff=edits(before,after)
                TurnChange(path,diff.sumOf {it.lengthB},diff.sumOf {it.lengthA})
            }.toList().also {summaries[head]=it}
    }

    @Synchronized fun diff(thread:String,id:String,path:String):String = repository { repo ->
        val files=entries(repo,repo.resolve(ref(thread,id)))
        val (before,after)=images(repo,files,path)
        val edits=edits(before,after)
        val out=java.io.ByteArrayOutputStream()
        org.eclipse.jgit.diff.DiffFormatter(out).use { it.format(edits,before,after) }
        val original=if("before/$path" in files)"a/$path" else "/dev/null"
        "--- $original\n+++ b/$path\n"+out.toString("UTF-8")
    }

    @Synchronized fun undo(thread:String,id:String):Int=repository { repo->
        val files=entries(repo,requireNotNull(repo.resolve(ref(thread,id))){"未找到本轮快照"})
        val paths=files.keys.filter {it.startsWith("after/")}.map {it.removePrefix("after/")}
        val pending=mutableListOf<String>()
        ObjectInserter.Formatter().use { format->
            for(path in paths){
                val f=resolve(path)
                check(!f.exists() || f.isFile){"路径已改变：$path"}
                val current=if(f.isFile)f.inputStream().use {format.idFor(Constants.OBJ_BLOB,f.length(),it)} else null
                if(current==files["before/$path"])continue
                check(current==files["after/$path"]){"$path 在本轮之后又有修改，已保留当前内容"}
                pending+=path
            }
        }
        // Validate all files first. An interrupted restore can resume from either recorded image.
        for(path in pending){
            val target=resolve(path)
            val original=files["before/$path"]
            if(original==null)check(target.delete()){"无法移除本轮创建的 $path"} else {
                val temp=File.createTempFile(".aide-undo-",null,target.parentFile)
                try {
                    temp.outputStream().use {repo.open(original).copyTo(it)}
                    temp.setExecutable(target.canExecute(),true)
                    Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                } finally {temp.delete()}
            }
        }
        pending.size
    }
}
