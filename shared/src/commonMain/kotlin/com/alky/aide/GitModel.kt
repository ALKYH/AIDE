package com.alky.aide

data class GitNode(val id:String,val title:String,val author:String,val parents:List<String>,val refs:List<String>,val before:List<String>,val after:List<String>,val hasChild:Boolean,val time:Long)
data class GitChange(val path:String,val index:String?,val worktree:String?,val indexFrom:String?=null,val worktreeFrom:String?=null)
data class GitWorkingTree(val branch:String,val changes:List<GitChange>,val tracked:Set<String>,val ignored:Set<String>)
data class GitRemote(val name:String,val url:String)
data class GitStash(val id:String,val title:String)
data class GitView(val branch:String,val branches:List<String>,val changes:List<GitChange>,val commits:List<GitNode>,val remotes:List<GitRemote>,val stashes:List<GitStash>,val trackingBranches:List<String>,val trackingRemote:String?,val trackingBranch:String?)

/** Feed in topological order. Keep active lanes across merges on both platforms. */
class CommitGraph {
    private val pending = mutableListOf<String>()

    fun node(id: String, title: String, author: String, parents: List<String>, refs: List<String>, time: Long): GitNode {
        val hasChild = id in pending
        if (!hasChild) pending.add(id)
        val before = pending.toList()
        val lane = pending.indexOf(id)
        pending.removeAt(lane)
        pending.addAll(lane, parents.filterNot { it in pending })
        return GitNode(id, title, author, parents, refs, before, pending.toList(), hasChild, time)
    }
}

data class DiffLine(val text:String,val sign:Char=' ',val old:Int?=null,val new:Int?=null)
private val hunkHeader=Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@.*""")

fun diffLines(patch:String):List<DiffLine> = buildList {
    var old=0
    var new=0
    var hunk=false
    for(line in patch.removeSuffix("\n").lineSequence()){
        if(line.startsWith("@@ ")){
            val match=hunkHeader.matchEntire(line)
            hunk=match!=null
            if(match!=null){old=match.groupValues[1].toIntOrNull() ?: 0;new=match.groupValues[2].toIntOrNull() ?: 0}
            add(DiffLine(line,'@'))
        }else if(hunk && line.isNotEmpty() && line.first() in " +-"){
            val sign=line.first()
            add(DiffLine(line.drop(1),sign,if(sign!='+')old++ else null,if(sign!='-')new++ else null))
        }else{
            if(line.startsWith("diff --git "))hunk=false
            add(DiffLine(line))
        }
    }
}

val gitPages=linkedMapOf("提交图" to "history","变更" to "file","分支" to "graph","远程" to "cloud","储藏" to "save")
