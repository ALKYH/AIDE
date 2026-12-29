package com.alky.aide

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.*
import org.eclipse.jgit.revwalk.*
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import java.io.File
import kotlin.concurrent.read

data class GitNode(val id:String,val title:String,val author:String,val parents:List<String>,val refs:List<String>,val before:List<String>,val after:List<String>,val hasChild:Boolean,val time:Long)
data class GitChange(val path:String,val index:String?,val worktree:String?,val indexFrom:String?=null,val worktreeFrom:String?=null)
data class GitWorkingTree(val branch:String,val changes:List<GitChange>,val tracked:Set<String>,val ignored:Set<String>)
data class GitRemote(val name:String,val url:String)
data class GitStash(val id:String,val title:String)
data class GitView(val branch:String,val branches:List<String>,val changes:List<GitChange>,val commits:List<GitNode>,val remotes:List<GitRemote>,val stashes:List<GitStash>,val trackingBranches:List<String>,val trackingRemote:String?,val trackingBranch:String?)

class ProjectGit(private val ws:Workspace) {
    private val directory=if(ws.isRepository) File(ws.root,".git") else File(ws.projectDir,"history.git")
    fun <T> useRepo(block:(Git)->T):T = ws.checkoutLock.read {
        check(WorkspaceStorage.prefs(ws.context).getString("root."+ws.projectId,null)==ws.root.path){"工作区位置已改变，请重新打开"}
        if(System.getProperty("user.home").isNullOrBlank()) System.setProperty("user.home",ws.context.filesDir.path)
        val repo=FileRepositoryBuilder().setGitDir(directory).setWorkTree(ws.root).build()
        Git(repo).use { git ->
            if(!repo.objectDatabase.exists()) {
                repo.create()
                repo.updateRef(Constants.HEAD).link("refs/heads/main")
            }
            // Shared storage may synthesize Unix permission bits. Keep the index mode when comparing content.
            val location=WorkspaceStorage.prefs(ws.context).getString("mode."+ws.projectId,null)
            if(location!=WorkspaceStorage.internal && repo.config.getBoolean("core",null,"filemode",true)){
                repo.config.setBoolean("core",null,"filemode",false)
            }
            block(git)
        }
    }
    fun workingTree():GitWorkingTree = useRepo {git->
        val status=git.status().call()
        val index=git.repository.readDirCache()
        val tracked=(0 until index.entryCount).mapTo(hashSetOf()){index.getEntry(it).pathString}
        GitWorkingTree(git.repository.branch,readGitChanges(git,status),tracked,status.ignoredNotInIndex)
    }

    fun view(limit:Int):GitView=useRepo { git ->
        val repo=git.repository
        val heads=git.branchList().call()
        val tracking=repo.refDatabase.getRefsByPrefix(Constants.R_REMOTES).filterNot {it.isSymbolic || it.name.endsWith("/HEAD")}
        val refs=heads+tracking
        val labels=refs.groupBy({it.objectId.name},{Repository.shortenRefName(it.name)})
        val changes=readGitChanges(git)
        val pending=mutableListOf<String>()
        val commits=RevWalk(repo).use { walk ->
            walk.sort(RevSort.TOPO);walk.sort(RevSort.COMMIT_TIME_DESC,true)
            (refs.map {it.objectId}+listOfNotNull(repo.resolve(Constants.HEAD))).distinct().forEach { walk.markStart(walk.parseCommit(it)) }
            walk.asSequence().take(limit).map { commit ->
                val id=commit.name
                val hasChild=id in pending
                if(!hasChild) pending.add(id)
                val before=pending.toList()
                val lane=pending.indexOf(id);pending.removeAt(lane)
                val parents=commit.parents.map { it.name }
                pending.addAll(lane,parents.filterNot {it in pending})
                GitNode(id,commit.shortMessage,commit.authorIdent.name,parents,labels[id].orEmpty(),before,pending.toList(),hasChild,commit.commitTime.toLong()*1000)
            }.toList()
        }
        val upstream=BranchConfig(repo.config,repo.branch)
        GitView(repo.branch,heads.map { Repository.shortenRefName(it.name) },changes,commits,
            repo.config.getSubsections("remote").sorted().map {GitRemote(it,displayRemote(repo.config.getString("remote",it,"url").orEmpty()))},
            git.stashList().call().map {GitStash(it.name,it.shortMessage)},tracking.map {it.name.removePrefix(Constants.R_REMOTES)},upstream.remote,upstream.merge?.removePrefix(Constants.R_HEADS))
    }
    fun commit(message:String,author:String,email:String)=useRepo { git ->
        require(message.isNotBlank()){"请输入提交信息"}
        require(author.isNotBlank() && email.contains('@')){"请在设置中填写 Git 身份"}
        check(git.status().call().conflicting.isEmpty()){"请先解决冲突并暂存文件"}
        git.commit().setMessage(message.trim()).setAuthor(author,email).setCommitter(author,email).setAllowEmpty(false).call()
    }
    fun checkout(branch:String,create:Boolean)=useRepo { git ->
        require(Repository.isValidRefName("refs/heads/"+branch)){"分支名无效"}
        check(git.status().call().isClean){"请先提交工作区更改"}
        git.checkout().setName(branch).setCreateBranch(create).call()
        ws.invalidateBuild()
    }
    fun referenceAt(id:String,name:String,action:String)=useRepo {git->
        val tag=action=="创建标签"
        require(Repository.isValidRefName((if(tag)Constants.R_TAGS else Constants.R_HEADS)+name)){"名称无效"}
        val commit=RevWalk(git.repository).use {it.parseCommit(ObjectId.fromString(id))}
        when(action){
            "创建标签"->git.tag().setAnnotated(false).setName(name).setObjectId(commit).call()
            "从此创建分支"->git.branchCreate().setName(name).setStartPoint(commit).call()
            "从此创建并切换分支"->{
                check(git.status().call().isClean){"请先提交或储藏工作区更改"}
                git.checkout().setCreateBranch(true).setName(name).setStartPoint(commit).call()
                ws.invalidateBuild()
            }
            else->error("未知引用操作")
        }
        Unit
    }
    fun merge(branch:String,author:String,email:String)=useRepo {git ->
        require(author.isNotBlank() && email.contains('@')){"请在设置中填写 Git 身份"}
        check(git.status().call().isClean){"请先提交工作区更改"}
        val repo=git.repository
        val other=requireNotNull(repo.findRef("refs/heads/"+branch))
        repo.config.apply { setString("user",null,"name",author);setString("user",null,"email",email);save() }
        val result=git.merge().include(other).call()
        ws.invalidateBuild()
        check(result.mergeStatus.isSuccessful){"合并状态 "+result.mergeStatus+"，请在编辑器处理冲突后提交。"}
    }
    internal fun reviewPatch(commit:String?, layerFilter:String?=null, policy:ToolReviewPolicy=ToolReviewPolicy()):String {
        val patch=if(commit!=null){
            require(useRepo {it.repository.resolve("$commit^{commit}")}!=null){"找不到所选提交"}
            diffInternal(null,commit,review=policy).takeUnless {it=="无文本差异"}.orEmpty()
        }else listOf("暂存区","工作区").filter {layerFilter==null || layerFilter==it}.mapNotNull {layer->
            diffInternal(null,null,layer,review=policy).takeUnless {it=="无文本差异"}?.let {"$layer\n$it"}
        }.joinToString("\n")
        check(patch.isNotBlank()){"所选范围没有变更"}
        return patch
    }

    fun diff(path:String?,commit:String?,layer:String="全部",oldPath:String?=null):String =
        diffInternal(path,commit,layer,oldPath)

    private fun diffInternal(path:String?,commit:String?,layer:String="全部",oldPath:String?=null,review:ToolReviewPolicy?=null):String=useRepo {git ->
        val repo=git.repository
        repo.newObjectReader().use {reader ->
            fun tree(id:ObjectId?):org.eclipse.jgit.treewalk.AbstractTreeIterator =
                if(id==null)org.eclipse.jgit.treewalk.EmptyTreeIterator() else org.eclipse.jgit.treewalk.CanonicalTreeParser(null,reader,id)
            RevWalk(repo).use {walk ->
                val revision=repo.resolve(commit ?: "HEAD")?.let {walk.parseCommit(it)}
                val old=if(commit==null) revision else revision?.parents?.firstOrNull()?.let { walk.parseCommit(it) }
                val index=org.eclipse.jgit.dircache.DirCacheIterator(repo.readDirCache())
                val previous=if(commit==null && layer=="工作区")index else tree(old?.tree)
                val next=if(commit==null && layer=="暂存区")index else if(commit==null)org.eclipse.jgit.treewalk.FileTreeIterator(repo) else tree(revision?.tree)
                val bytes=java.io.ByteArrayOutputStream()
                val limit=64000
                val full=java.io.EOFException()
                val bounded=object:java.io.OutputStream(){
                    override fun write(b:Int){
                        if(bytes.size()>=limit)throw full
                        bytes.write(b)
                    }
                    override fun write(b:ByteArray,off:Int,len:Int){
                        val count=minOf(len,limit-bytes.size())
                        bytes.write(b,off,count)
                        if(count<len)throw full
                    }
                }
                var truncated=false
                org.eclipse.jgit.diff.DiffFormatter(bounded).use {fmt ->
                    fmt.setRepository(repo)
                    if(path!=null && oldPath!=null){
                        fmt.pathFilter=org.eclipse.jgit.treewalk.filter.PathFilterGroup.createFromStrings(listOf(oldPath,path))
                    }else if(path!=null)fmt.pathFilter=org.eclipse.jgit.treewalk.filter.PathFilter.create(path)
                    val matches=if(oldPath!=null)fmt.scanWithRenames(repo,previous,next) else fmt.scan(previous,next)
                    // A JGit PathFilter also matches descendants. Only format the exact file(s)
                    // requested, including deleted files which cannot be checked with isDirectory.
                    val entries=if(review!=null){
                        fun allowed(file:String)=file==org.eclipse.jgit.diff.DiffEntry.DEV_NULL || review.allowsBulkRead(file)
                        matches.filter {allowed(it.oldPath) && allowed(it.newPath)}.also {
                            if(it.size!=matches.size)bounded.write("已略过受保护文件的差异。\n".toByteArray())
                        }
                    }else if(path==null)matches else {
                        val allowed=setOfNotNull(path,oldPath,org.eclipse.jgit.diff.DiffEntry.DEV_NULL)
                        matches.filter {it.oldPath in allowed && it.newPath in allowed}
                    }
                    truncated=entries.size>40
                    try {entries.take(40).forEach(fmt::format)}
                    catch(e:java.io.EOFException){if(e!==full)throw e;truncated=true}
                }
                bytes.toString("UTF-8").ifBlank {"无文本差异"}+if(truncated)"\n… 差异预览已截断" else ""
            }
        }
    }
}
