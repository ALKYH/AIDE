package com.alky.aide

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.MergeCommand
import org.eclipse.jgit.lib.*
import org.eclipse.jgit.transport.*

internal fun displayRemote(url:String):String {
    val uri=runCatching {java.net.URI(url)}.getOrNull()
    if(uri?.host!=null)return java.net.URI(uri.scheme,null,uri.host,uri.port,uri.path,null,null).toASCIIString()
    return url.substringBefore('?').substringAfterLast('@')
}

// JGit 6.x handles additions and removals with separate commands. Publish both sides
// of a rename through the same index lock, including when filters or storage fail.
internal fun stageRename(git:Git,path:String,oldPath:String){
    val repo=git.repository
    val locked=repo.lockDirCache()
    try{
        val folder=java.nio.file.Files.createTempDirectory(repo.indexFile.parentFile.toPath(),"aide-index-").toFile()
        val file=java.io.File(folder,"index")
        try{
            val shadow=org.eclipse.jgit.storage.file.FileRepositoryBuilder().setGitDir(repo.directory)
                .setWorkTree(repo.workTree).setIndexFile(file).build()
            Git(shadow).use {staging->
                shadow.config.setBoolean("core",null,"filemode",repo.config.getBoolean("core",null,"filemode",true))
                val initial=shadow.lockDirCache()
                try{
                    val builder=initial.builder()
                    for(i in 0 until locked.entryCount)builder.add(locked.getEntry(i))
                    check(builder.commit()){"无法准备暂存区"}
                }finally{initial.unlock()}
                staging.add().addFilepattern(path).call()
                staging.add().setUpdate(true).addFilepattern(oldPath).call()
                val result=shadow.readDirCache()
                val builder=locked.builder()
                for(i in 0 until result.entryCount)builder.add(result.getEntry(i))
                check(builder.commit()){"无法写入暂存区"}
            }
        }finally{file.delete();java.io.File(folder,"index.lock").delete();folder.delete()}
    }finally{locked.unlock()}
}

internal fun ProjectGit.stage(path:String,stage:Boolean,oldPath:String?=null)=useRepo {git->
    val paths=listOfNotNull(path,oldPath).distinct()
    if(stage && oldPath!=null){
        stageRename(git,path,oldPath)
    }else if(stage){
        if(java.io.File(git.repository.workTree,path).exists())git.add().addFilepattern(path).call()
        else git.add().setUpdate(true).addFilepattern(path).call()
    }else if(git.repository.resolve(Constants.HEAD)==null){
        val remove=git.rm().setCached(true)
        paths.forEach(remove::addFilepattern)
        remove.call()
    }else{
        val reset=git.reset()
        paths.forEach(reset::addPath)
        reset.call()
    }
    Unit
}

internal fun ProjectGit.renameBranch(old:String,new:String)=useRepo {git->
    require(Repository.isValidRefName(Constants.R_HEADS+new)){"分支名无效"}
    git.branchRename().setOldName(old).setNewName(new).call()
}
internal fun ProjectGit.removeBranch(name:String)=useRepo {git->
    check(name!=git.repository.branch){"请先切换分支"}
    git.branchDelete().setBranchNames(name).setForce(false).call()
}
internal fun ProjectGit.saveRemote(name:String,address:String,edit:Boolean)=useRepo {git->
    require(name.matches(Regex("[a-zA-Z0-9_-][a-zA-Z0-9._-]*")) && Repository.isValidRefName("refs/remotes/$name/test")){"远程名称无效"}
    val url=URIish(repositoryAddress(address).toASCIIString())
    if(edit){
        git.remoteSetUrl().setRemoteName(name).setRemoteUri(url).call()
    }else{
        require(name !in git.repository.remoteNames){"远程名称已存在"}
        git.remoteAdd().setName(name).setUri(url).call()
    }
    Unit
}
internal fun ProjectGit.removeRemote(name:String)=useRepo {it.remoteRemove().setRemoteName(name).call()}
internal fun ProjectGit.sync(remote:String,action:String,token:String,invalidate:()->Unit)=useRepo {git->
    val repo=git.repository
    val config=RemoteConfig(repo.config,remote)
    val urls=if(action=="推送" && config.pushURIs.isNotEmpty())config.pushURIs else config.urIs
    require(urls.isNotEmpty()){"远程地址为空"}
    urls.forEach {repositoryAddress(it.toPrivateString())}
    val credentials=if(token.isNotBlank())githubCredentials(token) else null
    val upstream=BranchConfig(repo.config,repo.branch)
    val branch=upstream.merge?.takeIf {upstream.remote==remote && it.startsWith(Constants.R_HEADS)}?.removePrefix(Constants.R_HEADS) ?: repo.branch
    when(action){
        "获取"->git.fetch().setRemote(remote).setTimeout(90).setCredentialsProvider(credentials).call()
        "拉取"->{
            check(repo.fullBranch?.startsWith(Constants.R_HEADS)==true && git.status().call().isClean){"请先切换到本地分支并提交或储藏变更"}
            val result=git.pull().setRemote(remote).setRemoteBranchName(branch).setRebase(false)
                .setFastForward(MergeCommand.FastForwardMode.FF_ONLY).setTimeout(90).setCredentialsProvider(credentials).call()
            check(result.isSuccessful){"无法快进合并，请检查分支分歧"}
            invalidate()
        }
        "推送"->{
            val head=repo.fullBranch
            check(head!=null && head.startsWith(Constants.R_HEADS)){"请先切换到本地分支"}
            val results=git.push().setRemote(remote).setRefSpecs(RefSpec("$head:"+Constants.R_HEADS+branch)).setForce(false)
                .setTimeout(90).setCredentialsProvider(credentials).call().flatMap {it.remoteUpdates}
            check(results.isNotEmpty() && results.all {it.status in setOf(RemoteRefUpdate.Status.OK,RemoteRefUpdate.Status.UP_TO_DATE)}){
                results.joinToString {it.status.name+" "+it.message.orEmpty()}.ifEmpty {"远程没有返回推送结果"}
            }
        }
    }
    Unit
}

internal fun ProjectGit.saveStash(message:String,author:String,email:String,invalidate:()->Unit)=useRepo {git->
    require(author.isNotBlank() && '@' in email){"请先填写 Git 身份"}
    requireNotNull(git.repository.resolve(Constants.HEAD)){"请先创建一次提交"}
    val cmd=git.stashCreate().setIncludeUntracked(true).setPerson(PersonIdent(author,email))
    if(message.isNotBlank())cmd.setWorkingDirectoryMessage(message.trim())
    check(cmd.call()!=null){"没有可储藏的变更"}
    invalidate()
}
internal fun ProjectGit.restoreStash(id:String,action:String,invalidate:()->Unit)=useRepo {git->
    fun index():Int=git.stashList().call().indexOfFirst {it.name==id}.also {check(it>=0){"储藏已变更，请刷新"}}
    index()
    if(action!="删除储藏"){
        check(git.status().call().isClean){"请先提交或储藏当前变更"}
        try {val apply=git.stashApply().setStashRef(id);apply.setApplyIndex(true);apply.call()} finally {invalidate()}
    }
    if(action!="应用储藏")git.stashDrop().setStashRef(index()).call()
    Unit
}

internal fun ProjectGit.trackBranch(remoteBranch:String,name:String,invalidate:()->Unit)=useRepo {git->
    require(Repository.isValidRefName(Constants.R_HEADS+name)){"分支名无效"}
    check(git.status().call().isClean){"请先提交或储藏工作区变更"}
    val ref=Constants.R_REMOTES+remoteBranch
    requireNotNull(git.repository.exactRef(ref)){"请先获取远程分支"}
    git.checkout().setCreateBranch(true).setName(name).setStartPoint(ref)
        .setUpstreamMode(org.eclipse.jgit.api.CreateBranchCommand.SetupUpstreamMode.TRACK).call()
    invalidate()
}
