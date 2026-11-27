package com.alky.aide

import org.eclipse.jgit.api.Git
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitChangeTest {
    @get:Rule val tmp=TemporaryFolder()
    @Test fun renamedWorkingFileAndIndexHaveTheSameTwoPaths(){
        val root=tmp.newFolder()
        Git.init().setDirectory(root).call().use {git->
            val original=(1..60).joinToString("\n"){"line $it for the rename comparison"}
            root.resolve("old.txt").writeText(original)
            git.add().addFilepattern(".").call()
            git.commit().setAuthor("Tester","test@example.com").setMessage("initial").call()
            val dest=root.resolve("new.txt")
            assertTrue(root.resolve("old.txt").renameTo(dest))
            dest.appendText("\nextra line")
            assertEquals(GitChange("new.txt",null,"重命名",worktreeFrom="old.txt"),readGitChanges(git).single())
            stageRename(git,"new.txt","old.txt")
            assertEquals(GitChange("new.txt","重命名",null,indexFrom="old.txt"),readGitChanges(git).single())
            dest.appendText("\nmore")
            assertEquals("修改",readGitChanges(git).single().worktree)
        }
    }
    @Test fun headerLikeContentInsideAHunkKeepsItsSignAndBothLineNumbers(){
        val rows=diffLines("--- a/f\n+++ b/f\n@@ -7,2 +9,2 @@\n--- removed\n+++ added\n context\n")
        assertEquals(DiffLine("+++ b/f"),rows[1])
        assertEquals(DiffLine("-- removed",'-',7,null),rows[3])
        assertEquals(DiffLine("++ added",'+',null,9),rows[4])
        assertEquals(DiffLine("context",' ',8,10),rows[5])
    }
}
