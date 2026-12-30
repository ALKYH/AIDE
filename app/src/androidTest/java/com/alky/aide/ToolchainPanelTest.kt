package com.alky.aide

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.util.UUID

class ToolchainPanelTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val id=UUID.randomUUID().toString()
    private val ws=Workspace(context,id)
    private val sample=ToolchainScheme.parse("""
        {"scheme":"aide://schemas/toolchain/v1","id":"tools-demo","name":"脚本工坊","engine":"micropython",
         "steps":[{"name":"预检","args":["check.py"]},{"name":"快速","args":["fast.py"]},
                  {"name":"完整","args":["full.py"]}],"outputs":[],
         "ui":{"cards":[{"title":"运行选项","style":"card","items":[{"type":"status"},
             {"type":"choice","title":"运行方式","steps":[2,3],"style":"tabs"},
             {"type":"toggle","title":"运行前预检","step":1},
             {"type":"actions","layout":"row","buttons":[
                {"title":"仅预检","action":"run","steps":[1],"icon":"check"},
                {"title":"启动脚本","action":"run","style":"primary","icon":"play"}]}]},
             {"title":"高级选项","style":"fold","items":[{"type":"steps"},
              {"type":"actions","buttons":[{"title":"恢复默认","action":"reset"}]}]},
             {"title":"运行记录","items":[{"type":"log"}]}]}}
    """.trimIndent())
    private fun show(content:@Composable ()->Unit):ActivityScenario<Studio>{
        return ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity {activity->
            activity.setContent {
                AideTheme(context.getSharedPreferences("test-toolchain",0),false){
                    content()
                }
            }
        }
    }
    private fun tap(label:String){
        ui.onNodeWithText(label).performScrollTo().performClick()
    }
    @After fun cleanup(){
        ws.root.deleteRecursively()
        privateProjectDir(context,id).deleteRecursively()
        context.deleteSharedPreferences(projectPrefs(id))
        WorkspaceStorage.prefs(context).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
    }

    @Test fun gradleProbeDistinguishesPreviewFromProjectSources(){
        ws.write("Preview.java","class Preview {}")
        assertFalse(ws.requiresGradle())
        ws.write("src/Preview.java","class Preview {}")
        assertTrue(ws.requiresGradle())
        assertTrue(ws.file("src/Preview.java").delete())
        ws.write("src/Build.kt","val version = 1")
        assertTrue(ws.requiresGradle())
    }

    @Test fun chatGradleRepairsOnlyUniqueRootsAndRechecksApproval(){
        check(java.io.File(ws.root,".git").mkdirs())
        ws.write("one/settings.gradle.kts","")
        ws.preferences.edit().putString("gradleRoot","missing").apply()
        val first=ws.prepareRepoJob()
        assertEquals(RepoGradleRequest("one","assembleDebug"),first)
        ws.write("two/settings.gradle","")
        ws.preferences.edit().putString("gradleRoot","missing").apply()
        assertTrue(runCatching {ws.prepareRepoJob()}.exceptionOrNull()?.message.orEmpty().contains("/gradle"))
        ws.preferences.edit().putString("gradleRoot","two").putString("repoBuildTask",":app:assembleRelease").apply()
        assertEquals(RepoGradleRequest("two",":app:assembleRelease"),ws.prepareRepoJob())
        assertEquals("assembleDebug",ws.prepareRepoJob(sandbox=true).task)
        assertTrue(runCatching {ws.startRepoJob(false,approved=first)}.exceptionOrNull()?.message.orEmpty().contains("重新确认"))
        assertFalse(ws.preferences.contains("repoJob"))
    }

    @Test fun approvalPreviewInspectsOptionsWithoutRunningOrChangingTheProject(){
        show {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())){
                SchemePanelPreview(sample)
            }
        }.use {
            tap("仅预检")
            ui.onNodeWithText("运行预览").assertExists()
            ui.onNodeWithText("check.py").assertExists()
            ui.onNodeWithText("运行").assertDoesNotExist()
            ui.onNodeWithText("关闭").performClick()
            ui.onNodeWithText("完整").performClick()
            tap("运行前预检")
            tap("启动脚本")
            ui.onNodeWithText("full.py").assertExists()
            ui.onNodeWithText("fast.py").assertDoesNotExist()
            ui.onNodeWithText("check.py").assertDoesNotExist()
            ui.onNodeWithText("关闭").performClick()
            ui.runOnIdle {
                assertFalse(ws.preferences.contains("scheme.selection"))
                assertFalse(ws.preferences.contains(sample.optionsKey))
                assertFalse(ws.preferences.contains("scheme.job"))
                assertFalse(ws.preferences.contains("scheme.log."+sample.id))
            }
        }
    }

    @Test fun importedSchemeRequiresExplicitSaveAndDoesNotRun(){
        var saved:ToolchainScheme?=null
        show {ChatSchemeImport(sample.json(),ws.preferences,close={},saved={saved=it})}.use {
            ui.onNodeWithText("导入工具链方案").assertExists()
            ui.onNodeWithText("full.py",substring=true).assertExists()
            ui.runOnIdle {
                assertNull(saved)
                assertFalse(ws.preferences.contains("scheme.catalog"))
            }
            ui.onNodeWithText("保存并选用").performClick()
            ui.runOnIdle {
                assertEquals(sample,saved)
                assertEquals(sample.id,ws.preferences.getString("scheme.selection",null))
                assertFalse(ws.preferences.contains("scheme.job"))
                assertFalse(ws.preferences.contains("scheme.log."+sample.id))
            }
        }
    }

    @Test fun chatDialogShowsTheActualPlanAndOnlyRunsOnConfirmation(){
        preparePublication("[]",sample).save(ws.preferences)
        ws.preferences.edit().putString("scheme.log."+sample.id,"previous run").commit()
        var selected:ToolchainScheme?=null
        show {ChatSchemeDialog(sample,ws,true,close={},run={selected=it})}.use {
            ui.onNodeWithText("previous run").assertExists()
            ui.onNodeWithText("完整").performClick()
            tap("运行前预检")
            ui.onNodeWithText("full.py",substring=true).assertExists()
            ui.onNodeWithText("fast.py",substring=true).assertDoesNotExist()
            ui.onNodeWithText("check.py",substring=true).assertDoesNotExist()
            ui.runOnIdle {assertNull(selected)}
            ui.onNodeWithText("运行").performClick()
            ui.runOnIdle {
                assertNull(selected!!.ui)
                assertEquals("full.py",selected!!.steps.single().args.single())
                val options=schemeValues(ws.preferences.getString(sample.optionsKey,null).orEmpty())
                assertEquals(3,options.getInt("2"))
                assertEquals(0,options.getInt("1"))
            }
        }
        ws.write("full.py","print('complete', 6 * 7)")
        runBlocking {ws.startScheme(checkNotNull(selected),PythonWorkspace(ws){_,_,_->true})}
        val result=ws.preferences.getString("scheme.log."+sample.id,null).orEmpty()
        assertTrue(result,result.startsWith("运行成功") && "complete 42" in result)
    }

    @Test fun chatDialogRejectsAChangedSchemeBeforeExecution(){
        preparePublication("[]",sample).save(ws.preferences)
        show {ChatSchemeDialog(sample,ws,true,close={},run={fail("stale plan must not run")})}.use {
            ui.onNodeWithText("运行").assertIsEnabled()
            ws.preferences.edit().remove("scheme.catalog").commit()
            ui.onNodeWithText("运行").performClick()
            ui.onNodeWithText("无法运行").assertExists()
        }
    }

    @Test fun chatCanReleaseAMissingTermuxReplyWithoutLosingTheLastArtifact(){
        val scheme=builtinSchemes.first {it.engine==SchemeEngine.Termux}
        val job=UUID.randomUUID().toString()
        val artifact=UUID.randomUUID().toString()
        val file=ws.schemeResults(artifact).resolve("0")
        file.parentFile!!.mkdirs()
        file.writeText("last success")
        ws.preferences.edit().putString("scheme.job",job).putString("scheme.active",scheme.id)
            .putString("scheme.artifact."+scheme.id,artifact)
            .putString("scheme.files."+scheme.id,"[\"bundle.bin\"]").commit()
        show {ChatSchemeDialog(scheme,ws,false,close={},run={fail("a pending job must not run again")})}.use {
            ui.onNodeWithText("运行").assertIsNotEnabled()
            ui.onNodeWithText("bundle.bin").assertExists()
            ui.onNodeWithText("上次成功产物 · 任务结束后可导出").assertExists()
            ui.onNodeWithText("上次成功产物 · 导出文件").assertDoesNotExist()
            tap("结束等待")
            ui.onNodeWithText("取消").performClick()
            ui.runOnIdle {assertEquals(job,ws.preferences.getString("scheme.job",null))}
            tap("结束等待")
            ui.onNodeWithText("确认结束").performClick()
            ui.waitUntil(5000){!ws.preferences.contains("scheme.job")}
            ui.waitUntil(5000){ui.onAllNodesWithText("上次成功产物 · 导出文件").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("bundle.bin").assertHasClickAction()
            ui.onNodeWithText("已结束等待").assertExists()
            ws.finishScheme(job,Bundle().apply {putInt("exitCode",0)})
            assertEquals("已结束等待",ws.preferences.getString("scheme.log."+scheme.id,null))
            assertEquals("last success",file.readText())
        }
    }

    @Test fun shortcutWithoutOutputsKeepsPreviousArtifact(){
        val previous=UUID.randomUUID().toString()
        val job=UUID.randomUUID().toString()
        val artifact=ws.schemeResults(previous).resolve("0")
        artifact.parentFile!!.mkdirs()
        artifact.writeText("kept")
        ws.preferences.edit().putString("scheme.job",job).putString("scheme.active","demo")
            .putString("scheme.outputs","[]").putString("scheme.artifact.demo",previous)
            .putString("scheme.files.demo","[\"app.bin\"]").commit()
        ws.finishScheme(job,Bundle().apply {putInt("exitCode",0)})
        assertEquals(previous,ws.preferences.getString("scheme.artifact.demo",null))
        assertEquals("kept",artifact.readText())
        assertFalse(ws.preferences.contains("scheme.job"))
    }
}
