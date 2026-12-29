package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import org.eclipse.jgit.api.Git
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ProjectGitReviewTest {
    @Test fun fileDiffCannotReadARestrictedDescendantViaItsDirectory(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val id=UUID.randomUUID().toString()
        val root=WorkspaceStorage.open(context,id)
        try {
            Git.init().setDirectory(root).call().use {git->
                val dir=root.resolve("src").apply {mkdirs()}
                val public=dir.resolve("public.txt").apply {writeText("old-public\n")}
                val sensitive=dir.resolve("private.txt").apply {writeText("old-private\n")}
                git.add().addFilepattern(".").call()
                git.commit().setMessage("base").setAuthor("Test","test@localhost")
                    .setCommitter("Test","test@localhost").call()
                public.writeText("new-public\n")
                sensitive.writeText("new-private\n")
                val ws=Workspace(context,id)
                val repo=ProjectGit(ws)
                fun diff(path:String)=ws.inspectTool("git_diff",JSONObject().put("path",path))
                assertEquals("无文本差异",diff("src"))
                val exact=diff("src/public.txt")
                assertTrue("new-public" in exact)
                assertFalse("private" in exact)
                assertTrue("new-private" in repo.reviewPatch(null,"工作区"))
                val policy=ToolReviewPolicy(blockedPaths=listOf("PRIVATE.txt"))
                val safe=repo.reviewPatch(null,"工作区",policy)
                assertTrue("new-public" in safe)
                assertFalse("private" in safe)
                kotlinx.coroutines.runBlocking {
                    val hits=ws.searchSource("new-",policy=policy)
                    assertEquals(listOf("src/public.txt"),hits.map {it.path})
                }
                assertTrue(dir.deleteRecursively())
                assertEquals("无文本差异",diff("src"))
                assertTrue("old-public" in diff("src/public.txt"))
                assertFalse("old-private" in diff("src/public.txt"))
            }
        } finally {
            root.deleteRecursively()
            privateProjectDir(context,id).deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(context).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }
}
