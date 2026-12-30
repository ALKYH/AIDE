package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test

class ToolReviewUiTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val settings=context.getSharedPreferences("tool-review-tests",0)
    private val gate=ToolReviewGate(settings)

    @Before @After fun reset(){settings.edit().clear().commit()}

    @Test fun onlySettingsChangeDefaults(){
        gate.select(ExecutionAccess.Auto)
        assertEquals(ExecutionAccess.Restricted,ToolReviewGate(settings).access)
        gate.setDefault(ExecutionAccess.Auto)
        gate.select(ExecutionAccess.Restricted)
        assertEquals(ExecutionAccess.Auto,ToolReviewGate(settings).access)
        gate.restoreDefault()
        assertEquals(ExecutionAccess.Auto,gate.access)
        assertTrue(runCatching {gate.setDefault(ExecutionAccess.Full)}.isFailure)
        gate.setDefault(ExecutionAccess.Restricted)
        assertEquals(ExecutionAccess.Restricted,ToolReviewGate(settings).access)
    }

    private fun history()=ReviewEntry.entries(settings.getString(ReviewEntry.key,"").orEmpty())
    private suspend fun pending():ToolReviewPrompt=withTimeout(5000){
        while(gate.pending==null)delay(20)
        checkNotNull(gate.pending)
    }

    @Test fun autoFallsBackToOneRequestAndFullIsNotRestored()=runBlocking {
        val args=JSONObject().put("command","pwd")
        gate.select(ExecutionAccess.Auto)
        assertTrue(gate.allow("terminal_command",args))
        assertEquals(ReviewOutcome.Auto,history().first().outcome)
        args.put("command","bash build.sh")
        val result=async {gate.allow("terminal_command",args,grants=ConversationGrants())}
        val prompt=pending()
        assertFalse(prompt.canRemember)
        assertTrue(prompt.preview.contains("bash build.sh"))
        prompt.answer.complete(ReviewChoice.Reject)
        assertFalse(result.await())
        gate.select(ExecutionAccess.Full)
        assertTrue(gate.allow("terminal_command",args))
        assertEquals(ReviewOutcome.Full,history().first().outcome)
        assertNotEquals(ExecutionAccess.Full,ToolReviewGate(settings).access)
        gate.leaveFull()
        assertEquals(ExecutionAccess.Restricted,gate.access)
    }

    @Test fun switchingPermissionsInvalidatesAPendingCommand()=runBlocking {
        val args=JSONObject().put("command","bash build.sh")
        val request=async {gate.allow("terminal_command",args)}
        val old=pending()
        gate.select(ExecutionAccess.Auto)
        assertFalse(old.answer.complete(ReviewChoice.Once))
        assertFalse(request.await())
        assertNull(gate.pending)
        gate.select(ExecutionAccess.Full,true)
        assertTrue(gate.rootVerified)
        gate.leaveFull()
        assertFalse(gate.rootVerified)
        assertFalse(gate.permitted("list_root",JSONObject().put("path","/")))
    }

    private fun withExecutionPicker(
        busy:androidx.compose.runtime.MutableState<Boolean> = androidx.compose.runtime.mutableStateOf(false),
        test:(androidx.compose.runtime.MutableState<AgentMode>)->Unit
    ){
        val mode=androidx.compose.runtime.mutableStateOf(AgentMode.EXECUTE)
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            scenario.onActivity {activity->
                activity.setContent {
                    AideTheme(settings,false){
                        androidx.compose.runtime.CompositionLocalProvider(LocalReviewGate provides gate){
                            ExecutionModePicker(mode.value,{mode.value=it},busy.value)
                        }
                    }
                }
            }
            ui.onNodeWithContentDescription("对话模式，当前执行").performClick()
            ui.waitUntil(5000){ui.onAllNodesWithText("执行权限").fetchSemanticsNodes().isNotEmpty()}
            test(mode)
            ui.onNodeWithContentDescription("关闭执行设置").performClick()
            ui.waitUntil(5000){ui.onAllNodesWithText("执行权限").fetchSemanticsNodes().isEmpty()}
            ui.onNodeWithContentDescription("对话模式，当前"+mode.value.title).assert(
                SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                    "执行权限，当前"+gate.access.label))
        }
    }

    @Test fun switchingModeAndAccessInOneSheetKeepsEachChoice()=withExecutionPicker {mode->
        ui.onNodeWithText("计划").performClick()
        ui.waitUntil(3000){mode.value==AgentMode.PLAN}
        assertEquals(ExecutionAccess.Restricted,gate.access)
        ui.onNodeWithText("自动审批").performClick()
        ui.waitUntil(3000){gate.access==ExecutionAccess.Auto}
        assertEquals(AgentMode.PLAN,mode.value)
        ui.onNodeWithText("目标").performClick()
        ui.waitUntil(3000){mode.value==AgentMode.GOAL}
        assertEquals(ExecutionAccess.Auto,gate.access)
    }

    @Test fun fullAccessRequiresExplicitWarningConfirmation(){
        val busy=androidx.compose.runtime.mutableStateOf(false)
        withExecutionPicker(busy){
            fun open(){
                ui.onNodeWithText("完全访问").performClick()
                ui.waitUntil(5000){ui.onAllNodesWithText("开启完全访问？").fetchSemanticsNodes().isNotEmpty()}
                assertEquals(ExecutionAccess.Restricted,gate.access)
            }
            open()
            ui.onNodeWithText("取消").performClick()
            ui.waitUntil(5000){ui.onAllNodesWithText("开启完全访问？").fetchSemanticsNodes().isEmpty()}
            open()
            ui.onNodeWithText("确认开启").performClick()
            ui.waitUntil(5000){gate.access==ExecutionAccess.Full &&
                ui.onAllNodesWithText("开启完全访问？").fetchSemanticsNodes().isEmpty()}
            assertFalse(gate.rootVerified)
            ui.runOnIdle {busy.value=true}
            ui.onNodeWithText("计划").assertIsNotEnabled()
            ui.onNodeWithText("限制访问").performClick()
            ui.waitUntil(3000){gate.access==ExecutionAccess.Restricted}
            ui.onNodeWithText("请在当前任务结束后切换").assertExists()
        }
    }

    @Test fun phoneApprovalChoosesOneScreenWithoutChangingDefault(){
        settings.edit().putString(phoneDisplayKey,"虚拟屏").commit()
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            scenario.onActivity {activity->activity.setContent {AideTheme(settings,false){ToolReviewDialog(gate)}}}
            runBlocking {
                for(accept in listOf(true,false)){
                    val choice=PhoneRoute()
                    val request=async(Dispatchers.Main){gate.allow(phoneTool,phoneArgs("查看计数"),phoneRoute=choice)}
                    pending()
                    ui.waitUntil(8000){ui.onAllNodesWithText("虚拟屏").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithText("虚拟屏").assertIsSelected()
                    ui.onNodeWithText("主屏").performClick()
                    ui.onNodeWithText("主屏").assertIsSelected()
                    ui.onNodeWithText(if(accept)"仅允许这次" else "拒绝").performClick()
                    assertEquals(accept,withTimeout(5000){request.await()})
                    assertEquals(if(accept)PhoneScreen.Main else PhoneScreen.Virtual,choice.screen)
                    assertEquals("虚拟屏",settings.getString(phoneDisplayKey,null))
                    ui.waitUntil(8000){ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isEmpty()}
                }
                gate.select(ExecutionAccess.Full,true)
                val automatic=PhoneRoute()
                assertTrue(gate.allow(phoneTool,phoneArgs("打开地图"),phoneRoute=automatic))
                assertEquals(PhoneScreen.Virtual,automatic.screen)
            }
        }
    }

    @Test fun approveOneOperationThenRejectTheSameRequest(){
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            scenario.onActivity {activity->
                activity.setContent {AideTheme(settings,false){ToolReviewDialog(gate)}}
            }
            runBlocking {
                for(allow in listOf(true,false)){
                    val request=async(Dispatchers.Main){
                        gate.allow("terminal_command",JSONObject().put("command","echo sample-value"),project="测试项目")
                    }
                    pending()
                    ui.waitUntil(8000){ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithText("echo sample-value",substring=true).assertExists()
                    assertFalse(request.isCompleted)
                    ui.onNodeWithText(if(allow)"仅允许这次" else "拒绝").performClick()
                    assertEquals(allow,withTimeout(4000){request.await()})
                    ui.waitUntil(8000){ui.onAllNodesWithText("仅允许这次").fetchSemanticsNodes().isEmpty()}
                }
            }
        }
        assertEquals(listOf(ReviewOutcome.Rejected,ReviewOutcome.Approved),history().map {it.outcome})
        assertFalse(settings.getString(ReviewEntry.key,"").orEmpty().contains("sample-value"))
    }

    @Test fun conversationApprovalCanBeReusedOnlyForThatToolAndRevoked(){
        ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
            .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {scenario->
            scenario.onActivity {activity->
                activity.setContent {AideTheme(settings,false){ToolReviewDialog(gate)}}
            }
            runBlocking {
                val grants=ConversationGrants()
                suspend fun write(path:String)=gate.allow("write_file",JSONObject().put("path",path),grants=grants)
                val request=async(Dispatchers.Main){write("one.kt")}
                assertTrue(pending().canRemember)
                ui.waitUntil(8000){ui.onAllNodesWithText("本对话内始终允许").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithText("本对话内始终允许").performClick()
                assertTrue(withTimeout(4000){request.await()})
                assertTrue(withTimeout(3000){write("two.kt")})
                assertEquals(List(2){ReviewOutcome.Conversation},history().map {it.outcome})
                assertFalse(withTimeout(3000){write("../blocked.kt")})
                suspend fun reject(eligible:Boolean,call:suspend ()->Boolean){
                    val job=async(Dispatchers.Main){call()}
                    val prompt=pending()
                    assertEquals(eligible,prompt.canRemember)
                    prompt.answer.complete(ReviewChoice.Reject)
                    assertFalse(withTimeout(3000){job.await()})
                }
                reject(false){write(".env")}
                reject(true){gate.allow("replace_at",JSONObject().put("path","a.kt"),grants=grants)}
                reject(true){gate.allow("write_file",JSONObject().put("path","a.kt"),grants=ConversationGrants())}
                assertTrue(withTimeout(3000){gate.allow("terminal_command",JSONObject().put("command","pwd"))})
                reject(false){gate.allow("terminal_command",JSONObject().put("command","pwd > report"))}
                ui.runOnUiThread {grants.clear()}
                reject(true){write("three.kt")}
                val waiting=async(Dispatchers.Main){write("four.kt")}
                val prompt=pending()
                ui.runOnUiThread {grants.close()}
                prompt.answer.complete(ReviewChoice.Conversation)
                assertFalse(withTimeout(3000){waiting.await()})
                assertFalse(write("five.kt"))
            }
        }
    }

    @Test fun automaticEditConsentIsBoundToThePathToolAndPolicy()=runBlocking {
        gate.select(ExecutionAccess.Auto)
        val grants=ConversationGrants()
        fun args(path:String)=JSONObject().put("path",path).put("content","test")
        suspend fun decide(tool:String,path:String,choice:ReviewChoice,eligible:Boolean=true){
            val job=async(Dispatchers.Main){gate.allow(tool,args(path),grants=grants)}
            val prompt=pending()
            assertEquals(eligible,prompt.canRemember)
            if(eligible && tool=="write_file")assertEquals(path,prompt.scope?.path)
            prompt.answer.complete(choice)
            assertEquals(choice!=ReviewChoice.Reject,withTimeout(3000){job.await()})
        }
        decide("write_file","a.kt",ReviewChoice.Conversation)
        assertTrue(withTimeout(3000){gate.allow("write_file",args("a.kt").put("content","second"),grants=grants)})
        decide("write_file","b.kt",ReviewChoice.Reject)
        decide("replace_at","a.kt",ReviewChoice.Reject)
        decide("write_file",".env",ReviewChoice.Reject,false)
        decide("build_apk","",ReviewChoice.Conversation)
        assertTrue(withTimeout(3000){gate.allow("build_apk",JSONObject(),grants=grants)})
        decide("install_apk","",ReviewChoice.Reject,false)
        decide("gradle_build","",ReviewChoice.Reject,false)
        ui.runOnUiThread {grants.revoke(grants.scopes.single {it.path=="a.kt"})}
        decide("write_file","a.kt",ReviewChoice.Reject)
        assertTrue(withTimeout(3000){gate.allow("build_apk",JSONObject(),grants=grants)})
        ui.runOnUiThread {grants.clear()}
        val job=async(Dispatchers.Main){gate.allow("build_apk",JSONObject(),grants=grants)}
        val prompt=pending()
        ui.runOnUiThread {grants.clear()}
        prompt.answer.complete(ReviewChoice.Conversation)
        assertFalse(withTimeout(3000){job.await()})
        assertTrue(grants.scopes.isEmpty())
    }

    @Test fun changingRulesOrArgumentsInvalidatesOpenPrompts(){
        runBlocking {
            val args=JSONObject().put("path","one.kt")
            val change=async(Dispatchers.Main){gate.allow("write_file",args)}
            val first=pending()
            args.put("path","other.kt")
            first.answer.complete(ReviewChoice.Once)
            assertFalse(withTimeout(3000){change.await()})
            val revoke=async(Dispatchers.Main){gate.allow("write_file",args)}
            val second=pending()
            settings.edit().putString(ToolReviewPolicy.key,ToolReviewPolicy(ReviewMode.ReadOnly).encode()).apply()
            second.answer.complete(ReviewChoice.Once)
            assertFalse(withTimeout(3000){revoke.await()})
            assertFalse(withTimeout(3000){gate.allow("write_file",args)})
            assertNull(gate.pending)
            assertEquals(List(3){ReviewOutcome.Blocked},history().map {it.outcome})
        }
    }

    @Test fun cancellingARequestCannotApproveTheNextTool(){
        runBlocking {
            val first=async(Dispatchers.Main){gate.allow("install_apk",JSONObject())}
            val cancelled=pending()
            val second=async(Dispatchers.Main){gate.allow("sandbox_open",JSONObject())}
            first.cancelAndJoin()
            val current=pending()
            assertNotSame(cancelled,current)
            assertFalse(cancelled.answer.complete(ReviewChoice.Once))
            assertFalse(second.isCompleted)
            current.answer.complete(ReviewChoice.Reject)
            assertFalse(withTimeout(3000){second.await()})
            assertNull(gate.pending)
            assertEquals(listOf(ReviewOutcome.Rejected,ReviewOutcome.Cancelled),history().map {it.outcome})
        }
    }
}
