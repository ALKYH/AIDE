package com.alky.aide

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class SkydiveTest {
    @Test fun privateScreenAndCaptureChoicesAreScopedToOneTool(){
        val route=PhoneRoute()
        assertEquals(PhoneScreen.Virtual,route.screen)
        route.approve(PhoneScreen.Main)
        assertEquals(PhoneScreen.Main,route.screen)
        assertEquals(PhoneScreen.Virtual,PhoneRoute().screen)
        for(channel in listOf("Root","Shizuku","无障碍")){
            assertEquals(PhonePixels.Controls,phonePixels(true,true,channel,true))
            assertEquals(PhonePixels.Controls,phonePixels(false,false,channel,true))
            assertEquals(PhonePixels.Window,phonePixels(false,true,channel,true))
            assertEquals(if(channel=="无障碍")PhonePixels.Projection else PhonePixels.Controls,
                phonePixels(false,true,channel,false))
        }
        for(raw in listOf("已从悬浮窗打断","手机操作已停止","未共享屏幕，任务未启动","尚未完成","本轮已停止 · 锁屏")){
            val receipt=PhoneReceipt.from(raw)
            assertEquals("failed",receipt.state)
            assertTrue(phoneToolPayload(receipt.detail,false).contains("不要重试"))
        }
        assertTrue(runCatching {phoneArguments(phoneArgs("查看").put("screen","主屏"))}.isFailure)
    }

    @Test fun plansAreScopedToLiteralQueriesAndCurrentScreens(){
        val clock=SkyTarget("Clock","com.google.android.deskclock",10120).localized(listOf("时钟"))
        val calc=SkyTarget("Calculator","org.fossify.math",10121).localized(listOf("计算器"))
        val task="打开时钟，点搜索，搜索「东京」，再打开计算器"
        val screen=SkyFrame("now","","button [1,2,3,4] [input]\nTextView [1,2,3,4] 日本东京都东京")
        val json="""{"status":"plan","frame":"now","steps":[["tap","搜索"],["type","东京"],["see","东京"],["open","org.fossify.math"],["calc","12×3="]]}"""
        fun parse(data:String)=SkyPlan.parse(data,screen,task,clock.pkg,listOf(clock,calc),true)
        assertEquals(5,parse(json)?.size)
        assertEquals("日本东京都东京",SkyPlan.evidence(screen,"东京"))
        assertNull(SkyPlan.evidence(screen,"input"))
        assertNull(parse("""{"status":"done"}"""))
        for((old,new) in listOf("now" to "stale","东京" to "大阪","搜索" to "发送","type" to "shell",
            "org.fossify.math" to "third.app","12×3=" to "C1+2=", "see" to "type"))
            assertTrue(parse(json.replace(old,new))!!.isEmpty())
    }

    @Test fun channelChoiceDoesNotSilentlyChangePrivileges(){
        assertEquals("无障碍",phoneChannel("自动",true,true))
        assertEquals("Shizuku",phoneChannel("自动",true,false))
        assertEquals("Shizuku",phoneChannel("Shizuku",true,true))
        assertEquals("无障碍",phoneChannel("自动",false,true))
        assertNull(phoneChannel("自动",false,false))
        assertNull(phoneChannel("Shizuku",false,true))
        assertNull(phoneChannel("无障碍",true,false))
        assertEquals("无障碍",phoneChannel("无障碍",true,true))
        assertEquals("Root",phoneChannel("Root",false,true))
        assertEquals("Root",phoneChannel("Root",true,false))
        assertNull(phoneChannel("unknown",true,true))
    }

    @Test fun naturalRequestsResolveInstalledAppsOnly(){
        val clock=SkyTarget("Clock","com.google.android.deskclock",10120).localized(listOf("时钟"))
        val calc=SkyTarget("Calculator","org.fossify.math",10121).localized(listOf("计算器"))
        val apps=listOf(calc,clock)
        val task="请帮我打开时钟，查看第一条闹钟，然后用计算器算出结果"
        assertEquals(task,apps.naturalPhoneTask(task))
        assertEquals(listOf(clock,calc),apps.requestedApps(task))
        assertEquals("Open Clock",apps.naturalPhoneTask("Open Clock"))
        assertEquals("时钟",skyLaunchName("请帮我打开时钟"))
        assertNull(skyLaunchName(task))
        assertEquals("请在时钟里搜索 Tokyo",apps.naturalPhoneTask("请在时钟里搜索 Tokyo"))
        assertEquals("接着点击 Count",apps.naturalPhoneTask("接着点击 Count",true))
        for(text in listOf("打开 Clockwork","接着点击 Count","在时钟里怎么设置","如何打开时钟","打开时钟时闪退","用计算器写一个项目","打开时钟吗？","打开不存在")){
            assertNull(text,apps.naturalPhoneTask(text))
        }
        assertNull((apps+calc.copy(pkg="com.miui.calculator").localized(listOf("计算器"))).naturalPhoneTask("打开计算器"))
    }

    @Test fun previousAppIsUserDataOnly(){
        val run=SkyProgress("task"){0L}
        val old=SkyFrame("old-ticket","image-content","TextView [1,2,3,4] unique-data-label\nbutton [1,2,3,4] [input]\nTextView [1,2,3,4] 验证码")
        run.record(SkyAction(SkyTool.OpenApp,old.id,emptyMap(),"new"),old,old.copy(id="next"),"old.pkg")
        assertTrue(run.previousScreens().contains("unique-data-label"))
        assertFalse(run.instructions().contains("unique-data-label"))
        for(value in listOf("old-ticket","image-content","[input]","验证码","1,2,3,4"))assertFalse(run.previousScreens().contains(value))
    }

    @Test fun calculatorShortcutsNeedFreshUnambiguousControls(){
        val pkg="org.fossify.math"
        val buttons="0123456789+-×÷=".mapIndexed {i,k->"button [1,${50+i*30},40,${75+i*30}] $k"}.joinToString("\n")
        val frame=SkyFrame("ticket","","TextView [1,3,40,10] 0\n"+buttons)
        fun plan(keys:String,id:String="ticket")=JSONObject().put("status","keypad").put("frame",id).put("keys",keys).toString()
        assertEquals("24×3=",SkyKeypad.plan(plan("24*3="),frame,pkg))
        assertTrue(SkyKeypad.available("other",frame))
        val accessible=frame.copy(controls=frame.controls.replace("TextView ","view "))
        assertTrue(SkyKeypad.available(pkg,accessible))
        assertFalse(SkyKeypad.available(pkg,accessible.copy(controls=accessible.controls.replace("] 0\nbutton [1,50","] 12\nbutton [1,50"))))
        assertEquals("8×124=",SkyKeypad.literal("打开计算器，计算 8 * 124 并回读结果"))
        assertEquals("275-12=",SkyKeypad.literal("Calculate 275-12="))
        for(text in listOf("8+9","计算 8+1.2","如果结果为空就计算 12+5","计算 1+2，计算 3+4","不要计算 1+2","计算 1+2/"))
            assertNull(SkyKeypad.literal(text))
        assertFalse(SkyKeypad.available("other",frame.copy(controls="Foreground package: another\n"+frame.controls)))
        assertFalse(SkyKeypad.available(pkg,frame.copy(controls=frame.controls+"\nbutton [1,2,3,4] [input]")))
        for(reply in listOf(plan("24×3=","expired"),plan("12+3"),plan("1+2=5"),plan("C1+2="))){
            assertThrows(SkyPause::class.java){SkyKeypad.plan(reply,frame,pkg)}
        }
        assertThrows(SkyPause::class.java){SkyKeypad.plan(plan("1+2="),frame.copy(controls=frame.controls+"\n"+buttons),pkg)}
    }

    @Test fun explicitPhoneRequestsOnly(){
        assertEquals("打开 Sky Test",directPhoneTask("请直接操作我的手机，打开 Sky Test"))
        assertEquals("点击 Count",directPhoneTask("手机操作：点击 Count"))
        assertEquals("tap Count",directPhoneTask("phone-use: tap Count"))
        assertEquals("tap Count",directPhoneTask("Skydive: tap Count"))
        for(text in listOf("Skydive 如何工作", "如何操作手机", "手机操作 需要权限吗", "手机操作： ", "手机操作："+"字".repeat(1201)))
            assertNull(directPhoneTask(text))
    }

    @Test fun quickTapIsBoundToExactAppAndAction(){
        val app=SkyTarget("Sky Test","dev.aide.skytest",10121)
        assertEquals(SkyQuickTap("Count",2),SkyQuickTap.parse(app.tapInstruction("打开 Sky Test，点击 Count 2 次")))
        assertEquals("点击 Count",app.tapInstruction("进入 dev.aide.skytest，再点击 Count"))
        for(text in listOf("打开 Sky，点击 Count","打开 Sky Test，点击 Count 6 次","打开 Sky Test，点击 Count，然后返回"))
            assertEquals(text,app.tapInstruction(text))
    }

    private class Device:SkydivePort {
        override val target="demo"
        var active=true
        var readOnly=false
        var broken=false
        var applied=0
        var seq=0
        override fun authorized(tool:SkyTool)=active && (!readOnly || tool==SkyTool.Observe)
        override suspend fun observe():SkyFrame {
            check(!broken)
            return SkyFrame("id"+(++seq),"/9j/"+"A".repeat(32),"Count "+applied)
        }
        override suspend fun apply(action:SkyAction){applied++}
    }
    private val device=Device()
    private var now=0L
    private val turn=SkydiveTurn(device){now}
    private fun tap(id:String="id1")=JSONObject().put("frame",id).put("x",479).put("y",799)
    private suspend fun read()=turn.execute("observe","skydive_observe",JSONObject()){fail();false}

    @Test fun phoneToolReceiptsAreConservativeAndExcerptsStayLocal(){
        assertEquals("ok",PhoneReceipt.from("助手 · 已核验").state)
        assertEquals("failed",PhoneReceipt.from("本轮超时，请核对").state)
        assertEquals("failed",PhoneReceipt.from("已打断").state)
        assertEquals("failed",PhoneReceipt.from("助手 ·  ").state)
        assertEquals("操作完成",phoneExcerpt("**操作完成**\n附件：secret.json",80))
        assertEquals("敏感内容已隐藏",phoneExcerpt("验证码 123456",80))
        assertEquals("敏感内容已隐藏",phoneExcerpt("api_key=abc",80))
        assertEquals("查看网站",phoneExcerpt("查看[网站](https://example.test)",80))
        assertEquals("简报",phoneExcerpt("简报\n\n[AIDE笔记 hidden]",80))
    }

    @Test fun phoneHandoffUsesExecutionToolOnly(){
        val grant=setOf(phoneTool,"read_file")
        assertTrue(phoneTool in modelTools(grant,AgentMode.EXECUTE))
        for(mode in listOf(AgentMode.PLAN,AgentMode.GOAL))assertFalse(phoneTool in modelTools(grant,mode))
        val fn=agentToolDefinitions(setOf(phoneTool)).getJSONObject(0).getJSONObject("function")
        assertEquals(phoneTool,fn.getString("name"))
        val parameters=fn.getJSONObject("parameters")
        assertFalse(parameters.getBoolean("additionalProperties"))
        assertEquals(1200,parameters.getJSONObject("properties").getJSONObject("task").getInt("maxLength"))
        val codex=codexToolDefinitions(grant,CodexSession())
        val device=(0 until codex.length()).map {codex.getJSONObject(it)}.single {it.getString("name")==phoneTool}
        assertEquals(parameters.toString(),device.getJSONObject("inputSchema").toString())
        assertFalse(codex.toString().contains("skydive_tap"))
        assertEquals("查天气" to "天气",phoneArguments(JSONObject().put("task","查天气").put("app","天气")))
        for(bad in listOf(JSONObject(),JSONObject().put("task"," "),JSONObject().put("task","x").put("app",12),
            JSONObject().put("task","x").put("intent","other")))
            assertTrue(runCatching {phoneArguments(bad)}.isFailure)
    }

    @Test fun appSwitchConsumesFrameAndResolvesUniqueLauncher()=runBlocking {
        val app=SkyTarget("日历","test.calendar",10121)
        val apps=listOf(app,SkyTarget("地图","test.maps",10122),SkyTarget("地图","test.maps2",10123))
        assertEquals(app,apps.resolveApp("日历"))
        assertEquals(app,apps.firstRequestedApp("先打开「日历」，再切换到地图"))
        assertNull(apps.firstRequestedApp("打开地图"))
        assertNull(apps.firstRequestedApp("解释日历是什么"))
        assertEquals(app,apps.resolveApp("test.calendar"))
        assertNull(apps.resolveApp("地图"))
        assertNull(apps.resolveApp("test"))
        val frame=read()
        val args=JSONObject().put("text","日历").put("frame",frame.frame.id)
        val next=turn.execute("switch",SkyTool.OpenApp.wire,args){true}
        assertNotEquals(frame.frame.id,next.frame.id)
        assertTrue(runCatching {turn.execute("again",SkyTool.OpenApp.wire,args){true}}.isFailure)
        assertTrue(runCatching {SkyTool.OpenApp.parse(args.put("text"," "))}.isFailure)
        assertEquals(1,device.applied)
    }

    @Test fun explicitCommandOnly(){
        assertNull(skyRequest("/skydiver"))
        assertNull(skyRequest("test /phone-use"))
        assertNull(skyRequest("/phone-user"))
        assertEquals("执行",skyRequest("/phone-use\n执行"))
        assertEquals(skyRequest("/skydive"),skyRequest("/phone-use"))
        assertNull(skyRequest("test /skydive"))
        assertEquals("执行",skyRequest("/skydive\n执行"))
        assertTrue(skyRequest("/skydive")!!.contains("不执行"))
        assertEquals(0,agentToolDefinitions(turn.tools).length())
    }

    @Test fun readOnlyGrantCannotEscalate()=runBlocking {
        device.readOnly=true
        val t=SkydiveTurn(device){now}
        device.readOnly=false
        assertEquals(setOf("skydive_observe"),t.tools)
        t.execute("o","skydive_observe",JSONObject()){false}
        assertTrue(runCatching {t.execute("a","skydive_tap",tap()){true}}.isFailure)
        assertEquals(0,device.applied)
    }

    @Test fun argumentsAreStrict(){
        listOf(tap().put("x",-1),tap().put("y",800),tap().put("x","42"),tap().put("x",4.5),
            tap().put("x",Long.MAX_VALUE),tap().put("package","elsewhere"),JSONObject()
        ).forEach {assertTrue(runCatching {SkyTool.Tap.parse(it)}.isFailure)}
        val text=JSONObject().put("frame","x").put("text","a".repeat(513))
        assertTrue(runCatching {SkyTool.Type.parse(text)}.isFailure)
        assertTrue(runCatching {SkyTool.Swipe.parse(tap().put("endX",479).put("endY",799))}.isFailure)
        assertEquals(480-1,SkyTool.Tap.parse(tap()).coordinates["x"])
    }

    @Test fun approvalIsForOneFrameAndOneCall()=runBlocking {
        val before=read()
        val after=turn.execute("a","skydive_tap",tap()){true}
        assertNotEquals(before.frame.id,after.frame.id)
        assertEquals(true,after.changed)
        assertTrue(runCatching {turn.execute("a","skydive_tap",tap("id2")){true}}.isFailure)
        assertTrue(runCatching {turn.execute("b","skydive_tap",tap()){true}}.isFailure)
        assertEquals(1,device.applied)
    }

    @Test fun refusalStopsThisTurn()=runBlocking {
        read()
        assertTrue(runCatching {turn.execute("a","skydive_tap",tap()){false}}.isFailure)
        assertTrue(runCatching {turn.checkLive()}.isFailure)
        assertEquals(0,device.applied)
    }

    @Test fun rechecksTimeStopAndRevocationAfterApproval()=runBlocking {
        for(change in listOf<()->Unit>({now+=60001},{device.active=false},{turn.stop()})){
            device.active=true
            val frame=turn.execute("o"+device.seq,"skydive_observe",JSONObject()){false}.frame
            assertTrue(runCatching {turn.execute("a"+device.seq,"skydive_tap",tap(frame.id)){change();true}}.isFailure)
        }
        assertEquals(0,device.applied)
    }

    @Test fun unknownPostActionStateIsNotSuccess()=runBlocking {
        read()
        val fail=runCatching {turn.execute("a","skydive_tap",tap()){device.broken=true;true}}
        assertTrue(fail.exceptionOrNull()?.message.orEmpty().contains("勿重复"))
        assertTrue(runCatching {turn.checkLive()}.isFailure)
        assertEquals(1,device.applied)
    }

    @Test fun codexCanActOnFirstFrameWithoutAnObserveRequest()=runBlocking {
        val replies=listOf(
            """{"id":1,"result":{}}""",
            """{"id":2,"result":{"thread":{"id":"t"}}}""",
            """{"id":3,"result":{"turn":{"id":"u"}}}""",
            """{"id":4,"method":"item/tool/call","params":{"threadId":"t","turnId":"u","tool":"skydive_tap","callId":"tap1","arguments":{"frame":"id1","x":59,"y":432}}}""",
            """{"method":"turn/completed","params":{"threadId":"t","turn":{"id":"u","status":"completed"}}}"""
        )
        val out=StringWriter()
        val rpc=CodexRpc(replies.joinToString("\n").reader().buffered(),out.buffered(),"/work","model")
        rpc.session=skyCodexSession(true)
        val first=read().frame
        val history=JSONArray().put(msg("system","device")).put(skyInitialRequest("按 7",first))
        val result=rpc.step(history,turn.tools){}
        val call=requireNotNull(skyCall(result,turn.tools))
        val receipt=turn.execute(call.id,call.name,call.args){true}
        rpc.step(history.put(1,msg("user","按 7")).put(result).put(receipt.toolResult(call.id)),turn.tools){}
        assertEquals(1,device.applied)
        val sent=out.toString().lines().filter {it.isNotBlank()}.map(::JSONObject)
        val start=sent.first {it.optString("method")=="turn/start"}.getJSONObject("params")
        assertEquals("low",start.getString("effort"))
        val input=start.getJSONArray("input")
        assertEquals("按 7",input.getJSONObject(0).getString("text"))
        assertEquals("id1",JSONObject(input.getJSONObject(1).getString("text")).getString("frame"))
        assertEquals("image",input.getJSONObject(2).getString("type"))
        assertTrue(input.getJSONObject(2).getString("url").endsWith(first.jpeg))
    }
    @Test fun codexEphemeralTurnChecksIdentityAndConsumesItsImage()=runBlocking {
        val replies=listOf(
            """{"id":1,"result":{}}""",
            """{"id":2,"result":{"thread":{"id":"t"}}}""",
            """{"id":3,"result":{"turn":{"id":"u"}}}""",
            """{"id":11,"method":"item/tool/call","params":{"threadId":"t","tool":"skydive_observe","callId":"bad","arguments":{}}}""",
            """{"id":12,"method":"item/tool/call","params":{"threadId":"t","turnId":"wrong","tool":"skydive_observe","callId":"bad","arguments":{}}}""",
            """{"id":13,"method":"item/tool/call","params":{"threadId":"t","turnId":"u","tool":"read_file","callId":"bad","arguments":{}}}""",
            """{"id":14,"method":"item/tool/call","params":{"threadId":"t","turnId":"u","tool":"skydive_observe","callId":"c","arguments":{}}}""",
            """{"method":"turn/completed","params":{"threadId":"t","turn":{"id":"u","status":"completed"}}}"""
        )
        val out=StringWriter()
        val rpc=CodexRpc(replies.joinToString("\n").reader().buffered(),out.buffered(),"/work","model")
        rpc.session=CodexSession(skydive=true)
        val history=JSONArray().put(msg("system",skyInstructions)).put(msg("user","观察"))
        val call=rpc.step(history,turn.tools){}
        assertEquals("c",call.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        val receipt=read().toolResult("c")
        rpc.step(history.put(call).put(receipt),turn.tools){}
        val sent=out.toString().lines().filter {it.isNotBlank()}.map(::JSONObject)
        val params=sent.first {it.optString("method")=="thread/start"}.getJSONObject("params")
        assertTrue(params.getBoolean("ephemeral"))
        val dynamic=params.getJSONArray("dynamicTools")
        assertEquals(turn.tools,(0 until dynamic.length()).map {dynamic.getJSONObject(it).getString("name")}.toSet())
        assertTrue("skydive_open_app" in turn.tools)
        assertEquals(3,sent.count {it.has("error")})
        val parts=sent.last().getJSONObject("result").getJSONArray("contentItems")
        assertEquals("inputText",parts.getJSONObject(0).getString("type"))
        assertTrue(parts.getJSONObject(1).getString("imageUrl").startsWith("data:image/jpeg;base64,"))
        assertFalse(receipt.has("aideSkyJpeg"))
    }
}
