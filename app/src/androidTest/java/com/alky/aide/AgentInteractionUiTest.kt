package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AgentInteractionUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun show(content: @Composable () -> Unit): ActivityScenario<Studio> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return ActivityScenario.launch<Studio>(Intent(context, Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity { activity ->
            activity.setContent { AideTheme(context.getSharedPreferences("test-agent-theme",0),false) { content() } }
        }
    }

    @Test fun userCanEditAnOptionBeforeAnswering() {
        val question = AgentQuestion("用哪个布局？",listOf("列表","网格"))
        show { AgentQuestionSheet(true,question){} }.use {
            ui.onNodeWithContentDescription("语音输入").assertIsDisplayed()
            ui.onNodeWithText("网格").performClick()
            assertFalse(question.answer.isCompleted)
            ui.onNode(hasSetTextAction()).performTextReplacement("grid with labels")
            ui.onNodeWithText("提交回答").performClick()
            assertTrue(question.answer.isCompleted)
            assertEquals("grid with labels",runBlocking { question.answer.await() })
        }
    }

    @Test fun reviewReadsOnlyTheSelectedGitLayer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = java.util.UUID.randomUUID().toString()
        val root = WorkspaceStorage.open(context,id)
        try {
            org.eclipse.jgit.api.Git.init().setDirectory(root).call().use { git ->
                val one = root.resolve("first.txt")
                val two = root.resolve("second.txt")
                one.writeText("first"); two.writeText("second")
                git.add().addFilepattern(".").call()
                git.commit().setMessage("base").setAuthor("Test","test@localhost").setCommitter("Test","test@localhost").call()
                one.writeText("only-in-index")
                git.add().addFilepattern("first.txt").call()
                two.writeText("only-in-worktree")
                val repo = ProjectGit(Workspace(context,id))
                val staged = repo.reviewPatch(null,"暂存区")
                val working = repo.reviewPatch(null,"工作区")
                assertTrue("only-in-index" in staged); assertFalse("only-in-worktree" in staged)
                assertTrue("only-in-worktree" in working); assertFalse("only-in-index" in working)
            }
        } finally {
            root.deleteRecursively()
            privateProjectDir(context,id).deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(context).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    @Test fun skipDoesNotSelectADefault() {
        val question = AgentQuestion("选择目标",listOf("A","B"))
        show { AgentQuestionSheet(true,question){} }.use {
            ui.onNodeWithText("提交回答").assertIsNotEnabled()
            ui.onNodeWithText("跳过").performClick()
            assertTrue(question.answer.isCompleted)
            assertNull(runBlocking { question.answer.await() })
        }
    }
}
