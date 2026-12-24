package com.alky.aide

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
    private var requested by mutableStateOf(true)
    private var designTarget:ToolchainScheme?=null
    private var accepted:ToolchainScheme?=null
    private fun show():ActivityScenario<Studio>{
        return ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).onActivity {activity->
            activity.setContent {
                AideTheme(context.getSharedPreferences("test-toolchain",0),false){
                    var selected by pref(ws.preferences,"scheme.selection","android")
                    Box(Modifier.fillMaxSize().safeDrawingPadding()){
                        ToolchainPage(ws,false,selected,{selected=it},{accepted=it},if(requested)sample.json() else null,{requested=false},design={designTarget=it},
                            generatorRequested=false,consumeGenerator={}){it()}
                    }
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

    @Test fun versionFormIsLazyAndRemainsEditableAfterScrolling(){
        var version by mutableStateOf("42")
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            scenario.onActivity {activity->activity.setContent {
                AideTheme(context.getSharedPreferences("test-toolchain",0),false){
                    Box(Modifier.height(460.dp)){
                        PipelinePage(BuildTemplate.Debug,true,true,{},TerminalSource("构建"),
                            picker={SettingsInfo("工具链","Android")},
                            identity={Spacer(Modifier.height(360.dp))},selectSdk={SettingsInfo("编译 SDK","37.2")},
                            configure={Field(version,{version=it},"版本号")},
                            build={},sign={},distribute={})
                    }
                }
            }}
            val list=ui.onNode(hasScrollToIndexAction())
            ui.onNode(hasSetTextAction()).assertDoesNotExist()
            list.performScrollToIndex(1)
            ui.onNode(hasSetTextAction()).assertIsDisplayed().performTextReplacement("43")
            ui.runOnIdle {assertEquals("43",version)}
            list.performScrollToIndex(0)
            list.performScrollToIndex(1)
            ui.onNodeWithText("43").assertIsDisplayed()
        }
    }

    @Test fun previewDoesNotRunAndRealOptionsControlExecution(){
        show().use {
            tap("仅预检")
            ui.onNodeWithText("运行预览").assertExists()
            ui.onNodeWithText("关闭").performClick()
            ui.runOnIdle {assertNull(accepted);assertFalse(ws.preferences.contains("scheme.selection"))}
            tap("保存方案")
            ui.waitUntil(5000){ui.onAllNodesWithText("方案预览").fetchSemanticsNodes().isEmpty()}
            ui.onNodeWithText("完整").performClick()
            tap("运行前预检")
            ui.runOnIdle {
                val options=schemeValues(ws.preferences.getString(sample.optionsKey,null).orEmpty())
                assertEquals(3,options.getInt("2"))
                assertEquals(0,options.getInt("1"))
            }
            tap("启动脚本")
            ui.onNodeWithText("full.py").assertExists()
            ui.onNodeWithText("fast.py").assertDoesNotExist()
            ui.onNodeWithText("运行").performClick()
            ui.runOnIdle {
                assertNull(accepted!!.ui)
                assertEquals("full.py",accepted!!.steps.single().args.single())
            }
            ws.write("full.py","print('complete', 6 * 7)")
            runBlocking {ws.startScheme(accepted!!)}
            val result=ws.preferences.getString("scheme.log."+sample.id,null).orEmpty()
            assertTrue(result,result.startsWith("运行成功") && "complete 42" in result)
            tap("仅预检")
            ui.onNodeWithText("运行").performClick()
            ui.runOnIdle {assertEquals("check.py",accepted!!.steps.single().args.single())}
            tap("高级选项")
            tap("恢复默认")
            ui.runOnIdle {assertEquals("{}",ws.preferences.getString(sample.optionsKey,null))}
        }
    }

    @Test fun editingTheLayoutOfAnExistingToolchainUsesItsOwnMenu(){
        requested=false
        ws.preferences.edit().putString("scheme.catalog",JSONArray().put(sample.json()).toString())
            .putString("scheme.selection",sample.id).commit()
        show().use {
            ui.onNodeWithContentDescription("方案管理").performClick()
            ui.onNodeWithText("AI 设计面板").performClick()
            ui.runOnIdle {
                assertEquals(sample,designTarget)
                val plans=schemeCatalog(ws.preferences.getString("scheme.catalog","[]")!!)
                assertEquals(sample,plans.single {it.id==sample.id})
                assertNull(accepted)
            }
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
