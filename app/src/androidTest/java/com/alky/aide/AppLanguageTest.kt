package com.alky.aide

import android.app.LocaleManager
import android.content.Intent
import android.os.Build
import android.os.LocaleList
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Run with -e languageProbe yes on an idle, disposable AVD with the app locale set to en. */
class AppLanguageTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = ctx.getSharedPreferences("studio", 0)
    private val projects = ctx.getSharedPreferences("projects", 0)
    private val locations = WorkspaceStorage.prefs(ctx)

    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val matches = ui.onAllNodes(matcher)
        // Studio may have no Compose root for a few frames during locale recreation.
        ui.waitUntil(30_000) {
            matches.fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        ui.waitForIdle()
        return matches.onFirst()
    }

    private fun visible(label: String) =
        ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()

    private fun press(label: String) =
        node(hasText(label) or hasContentDescription(label)).performClick()

    // Only stable, non-secret fields. Chat contents, request credentials and live timestamps
    // are deliberately excluded. Read existing files directly without initializing a workspace.
    private fun snapshot(): List<Any?> {
        val id = projects.getString("active", "default")!!
        val project = ctx.getSharedPreferences(projectPrefs(id), 0)
        val root = File(checkNotNull(locations.getString("root.$id", null)))
        check(root.isDirectory)
        val sample = File(root, "tasks.md").takeIf { it.isFile && it.length() <= 256 * 1024 }
        return listOf(
            prefs.all.filterKeys { it in setOf("theme", "palette", "visualStyle", "numbers",
                "editorFont", "indent", "inlineCode", "modelEngine", "phone.access", "toolGroups") },
            projects.all.filterKeys { it == "active" || it.startsWith("label.") || it.startsWith("meta.") },
            locations.all.filterKeys { it == "default" || it.startsWith("root.") || it.startsWith("mode.") },
            project.all.filterKeys { it == "projectType" || it == "scheme.selection" || it == "lastFile" },
            id, root.canonicalPath, sample?.lastModified(), sample?.readBytes()?.contentHashCode()
        )
    }

    private fun verifyLocale(scenario: ActivityScenario<Studio>, chinese: Boolean) {
        val tag = if (chinese) "zh-Hans" else "en"
        val settings = if (chinese) "设置" else "Settings"
        val system = if (chinese) "跟随系统" else "System default"
        val preferences = if (chinese) "偏好" else "Preferences"
        ui.waitUntil(30_000) {
            AppLanguages.selection(ctx) == tag &&
                AppLanguages.current().getString(R.string.aide_settings) == settings
        }
        // A locale change recreates Studio. Allow either restored navigation or a fresh home.
        node(hasText(system) or hasText(preferences) or hasText(settings) or hasContentDescription(settings))
        scenario.onActivity { activity ->
            assertEquals(tag.substringBefore('-'), activity.resources.configuration.locales[0]?.language)
            assertEquals(settings, activity.getString(R.string.pref_settings))
            assertEquals(system, activity.getString(R.string.aide_system))
        }
        assertEquals(preferences, uiString(R.string.pref_preferences))
        assertEquals(if (chinese) "本地助手" else "Local assistant", displayModelName(offlineModel))
        assertEquals("custom/model", displayModelName("custom/model"))
        if (visible(system)) {
            node(hasText(if (chinese) "使用中" else "Selected")).assertIsDisplayed()
            press(if (chinese) "返回" else "Back")
        } else if (!visible(preferences)) {
            press(settings)
        }
        node(hasText(preferences)).assertIsDisplayed()
        press(if (chinese) "编辑器" else "Editor")
        node(hasText(if (chinese) "代码显示" else "Code display")).assertExists()
        val numbers = node(hasText(if (chinese) "显示行号" else "Line numbers") and isToggleable())
        if (prefs.getString("numbers", "开") == "开") numbers.assertIsOn() else numbers.assertIsOff()
        press(if (chinese) "返回" else "Back")
        node(hasText(preferences)).assertIsDisplayed()
        press(if (chinese) "语言" else "Language")
        node(hasText(system)).assertIsDisplayed()
        node(hasText(if (chinese) "使用中" else "Selected")).assertIsDisplayed()
        node(hasText("简体中文")).assertIsEnabled()
        node(hasText("English")).assertIsEnabled()
    }

    @Test fun switchLanguageWithoutChangingPreferencesOrProject() {
        assumeTrue(Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT >= 33 &&
            InstrumentationRegistry.getArguments().getString("languageProbe") == "yes")
        assertEquals("Start the emulator with --locales en", "en", AppLanguages.selection(ctx))
        val manager = ctx.getSystemService(LocaleManager::class.java)
        val originalLocales = manager.applicationLocales
        val guide = ctx.getSharedPreferences("first-run", 0)
        val completion = guide.all["complete"] as? Boolean
        val seed = mapOf("theme" to "深色", "numbers" to "关", "indent" to "2")
            .filterKeys { !prefs.contains(it) }
        try {
            if (completion != true) check(guide.edit().putBoolean("complete", true).commit())
            check(prefs.edit().apply { seed.forEach { (key, value) -> putString(key, value) } }.commit())
            val intent = Intent(ctx, Studio::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<Studio>(intent).use { scenario ->
                verifyLocale(scenario, chinese = false)
                val baseline = snapshot()
                press("简体中文")
                verifyLocale(scenario, chinese = true)
                assertTrue("Switching to Chinese changed saved data", baseline == snapshot())
                press("English")
                verifyLocale(scenario, chinese = false)
                assertTrue("Switching back to English changed saved data", baseline == snapshot())
                assertEquals(LocaleList.forLanguageTags("en"), manager.applicationLocales)
            }
        } finally {
            if (manager.applicationLocales != originalLocales) manager.applicationLocales = originalLocales
            check(prefs.edit().apply { seed.keys.forEach { remove(it) } }.commit())
            if (completion != true) check(guide.edit().apply {
                if (completion == null) remove("complete") else putBoolean("complete", completion)
            }.commit())
        }
    }
}
