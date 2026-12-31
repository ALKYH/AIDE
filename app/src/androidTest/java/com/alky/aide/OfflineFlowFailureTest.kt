package com.alky.aide

import androidx.test.platform.app.InstrumentationRegistry
import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt in on a clean, offline instance with -e offlineFailureProbe yes. */
class OfflineFlowFailureTest {
    @Test fun missingFileStopsBeforeNextCard() = runBlocking<Unit> {
        assumeTrue(disposableAgentDevice() && InstrumentationRegistry.getArguments().getString("offlineFailureProbe") == "yes")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        check(FlowModel(app, ModelSession()).offline)
        val project = UUID.randomUUID().toString()
        val storage = WorkspaceStorage.prefs(app)
        val folder = privateProjectDir(app, project)
        val root = File(folder, "workspace")
        check(root.mkdirs())
        try {
            check(storage.edit().putString("root.$project", root.path).commit())
            val shelf = FlowShelf(app, project)
            check(shelf.chat.edit().putString("projectType", "general").commit())
            val name = "missing.txt"
            val next = FlowNode(prompt = "查看助手能力")
            val id = shelf.create(FlowSpec("离线读取", listOf(FlowNode(prompt = "读取 $name"), next)))
            val schedule = FlowSchedule("interval", interval = 60)
            shelf.save(checkNotNull(shelf.get(id)).copy(schedule = schedule))
            val workspace = Workspace(app, project)
            assertFalse(workspace.file(name).exists())
            assertNull(FlowPermission(workspace, id).check("read_file", JSONObject().put("path", name)))

            assertTrue(withTimeout(30_000) { runTimedFlow(app, project, id, schedule) })

            val report = checkNotNull(shelf.get(id)?.report)
            assertEquals("failed", report.state)
            assertEquals(1, report.sent)
            assertEquals("failed", report.cards.values.single().first)
            assertFalse(shelf.text(id).contains(next.prompt))
            val key = shelf.chat.all.keys.single { it.startsWith("call.") }
            val receipt = JSONObject(checkNotNull(shelf.chat.getString(key, null)))
            assertEquals("read_file", receipt.getString("name"))
            assertEquals("failed", receipt.getString("state"))
        } finally {
            app.deleteSharedPreferences("workflows.$project")
            app.deleteSharedPreferences(projectPrefs(project))
            storage.edit().remove("root.$project").remove("mode.$project").remove("opened.$project").commit()
            folder.deleteRecursively()
        }
    }
}
