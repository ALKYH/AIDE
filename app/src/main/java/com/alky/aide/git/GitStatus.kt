package com.alky.aide

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffFormatter

// DiffFormatter's built-in rename pass reads both blobs from the object database.
// For unstaged edits the new bytes only exist in the working tree.
internal fun DiffFormatter.scanWithRenames(repo:org.eclipse.jgit.lib.Repository,
    old:org.eclipse.jgit.treewalk.AbstractTreeIterator,new:org.eclipse.jgit.treewalk.AbstractTreeIterator):List<DiffEntry>{
    if(new !is org.eclipse.jgit.treewalk.WorkingTreeIterator){
        setDetectRenames(true)
        return scan(old,new)
    }
    setDetectRenames(false)
    val detector=org.eclipse.jgit.diff.RenameDetector(repo)
    detector.addAll(scan(old,new))
    return repo.newObjectReader().use {reader->
        val sources=org.eclipse.jgit.diff.ContentSource.Pair(org.eclipse.jgit.diff.ContentSource.create(reader),
            org.eclipse.jgit.diff.ContentSource.create(org.eclipse.jgit.treewalk.FileTreeIterator(repo)))
        detector.compute(sources,org.eclipse.jgit.lib.NullProgressMonitor.INSTANCE)
    }
}

internal fun readGitChanges(git:Git,status:org.eclipse.jgit.api.Status=git.status().call()):List<GitChange>{
    val rows=(status.untracked+status.modified+status.missing+status.added+status.changed+status.removed+status.conflicting).associateWith {path->
        val index=when(path){in status.conflicting->"冲突";in status.added->"新增";in status.changed->"修改";in status.removed->"删除";else->null}
        val work=when(path){in status.conflicting->"冲突";in status.untracked->"未跟踪";in status.modified->"修改";in status.missing->"删除";else->null}
        GitChange(path,index,work)
    }.toMutableMap()
    fun detect(staged:Boolean,added:Set<String>,deleted:Set<String>){
        if(added.isEmpty() || deleted.isEmpty())return
        val repo=git.repository
        repo.newObjectReader().use {reader->
            val index=org.eclipse.jgit.dircache.DirCacheIterator(repo.readDirCache())
            val pair=if(staged){
                val head=repo.resolve("HEAD^{tree}") ?: return
                org.eclipse.jgit.treewalk.CanonicalTreeParser(null,reader,head) to index
            }else index to org.eclipse.jgit.treewalk.FileTreeIterator(repo)
            DiffFormatter(org.eclipse.jgit.util.io.DisabledOutputStream.INSTANCE).use {formatter->
                formatter.setRepository(repo)
                formatter.pathFilter=org.eclipse.jgit.treewalk.filter.PathFilterGroup.createFromStrings(added+deleted)
                for(entry in formatter.scanWithRenames(repo,pair.first,pair.second)){
                    if(entry.changeType!=DiffEntry.ChangeType.RENAME || entry.oldPath !in deleted || entry.newPath !in added)continue
                    val destination=rows[entry.newPath] ?: continue
                    val old=rows[entry.oldPath] ?: continue
                    rows[entry.newPath]=if(staged)destination.copy(index="重命名",indexFrom=entry.oldPath)
                        else destination.copy(worktree="重命名",worktreeFrom=entry.oldPath)
                    val residual=if(staged)old.copy(index=null) else old.copy(worktree=null)
                    if(residual.index==null && residual.worktree==null)rows.remove(entry.oldPath) else rows[entry.oldPath]=residual
                }
            }
        }
    }
    detect(true,status.added,status.removed)
    detect(false,status.untracked,status.missing)
    return rows.values.sortedBy {it.path}
}
