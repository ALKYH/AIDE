package com.alky.aide

import java.io.StringWriter
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CodexConversationTest {
    private val history=JSONArray().put(msg("user","hello"))
    private val ready=listOf("""{"id":1,"result":{}}""","""{"id":2,"result":{"thread":{"id":"t"}}}""")
    private val opened="""{"id":3,"result":{"turn":{"id":"r"}}}"""
    private val done="""{"method":"turn/completed","params":{"threadId":"t","turn":{"id":"r","status":"completed"}}}"""
    private fun run(lines:List<String>,session:CodexSession):Pair<String,List<JSONObject>> {
        val writer=StringWriter()
        val rpc=CodexRpc(lines.joinToString("\n").reader().buffered(),writer.buffered(),"/work","m")
        rpc.session=session
        val result=rpc.step(history,emptySet()){}
        return result.getString("content") to writer.toString().lineSequence().filter(String::isNotBlank).map(::JSONObject).toList()
    }
    @Test fun tokenFlowIgnoresStaleDeltasAndCompletedPrefixes(){
        val sink=TokenInbox()
        val pulses=TokenPulse(TokenFlow().also {it.inbox=sink})
        val delta="""{"method":"item/agentMessage/delta","params":{"threadId":"t","turnId":"r","itemId":"i","delta":"abc"}}"""
        val complete="""{"method":"item/completed","params":{"threadId":"t","turnId":"r","item":{"id":"i","type":"agentMessage","text":"abcd"}}}"""
        run(ready+opened+listOf(delta.replace("\"r\"","\"stale\""),delta,complete,done),CodexSession(pulses=pulses))
        val batch=TokenInbox.Batch()
        sink.drain(batch)
        assertEquals(5L,batch.up)
        assertEquals(4L,batch.down)
    }

    @Test fun filePartsBecomeTypedTurnInputs() {
        val frames=StringWriter()
        val rpc=CodexRpc((ready+opened+done).joinToString("\n").reader().buffered(),frames.buffered(),"/work","m")
        val parts=JSONArray("""[{"type":"text","text":"文件中的标记"},{"type":"image_url","image_url":{"url":"data:image/png;base64,AA=="}}]""")
        rpc.step(JSONArray().put(JSONObject().put("role","user").put("content",parts)).put(msg("user","看看附件")),emptySet()){}
        val inputs=frames.toString().trim().lines().map(::JSONObject).last().getJSONObject("params").getJSONArray("input")
        assertEquals("文件中的标记",inputs.getJSONObject(0).getString("text"))
        assertEquals("image",inputs.getJSONObject(1).getString("type"))
        assertEquals("data:image/png;base64,AA==",inputs.getJSONObject(1).getString("url"))
        assertEquals("看看附件",inputs.getJSONObject(2).getString("text"))
    }

    @Test fun usageFromTheWireSkipsStaleAndReplayedEventsAfterResume(){
        val usage="""{"method":"thread/tokenUsage/updated","params":{"threadId":"t","turnId":"r",
            "tokenUsage":{"last":{"totalTokens":50,"inputTokens":40,"cachedInputTokens":8,
            "outputTokens":10,"reasoningOutputTokens":2},"total":{"totalTokens":12050},"modelContextWindow":4000}}}"""
            .replace("\n","")
        val log=mutableListOf<TurnUsage>()
        val meter=TurnMeter(null,log::add)
        run(ready+opened+listOf(usage.replace("\"r\"","\"old\"").replace("12050","12000"),
            usage,usage,usage.replace("12050","12100"),done),CodexSession("stored",true,onUsage=meter::record))
        assertEquals(2,log.size)
        assertEquals(TokenParts(64,16,16,4),log.last().parts)
        assertEquals(4000L,log.last().last.capacity)
    }

    @Test fun interruptedTurnResumesOneOriginalThreadWithANewTurn(){
        val point=CodexCheckpoint("scope","t","prior")
        assertTrue(point.compatible("scope",true,false))
        assertFalse(point.compatible("changed",true,false))
        assertFalse(point.compatible("scope",false,false))
        assertFalse(point.compatible("scope",true,true))
        val stored=TurnCheckpoint("s",0,"owner",0,"q",false,codex=point)
        assertEquals(stored,TurnCheckpoint.decode(stored.encode()))
        val ids=mutableListOf<Pair<String,String>>()
        val session=CodexSession("t",true,checkpoint=point,onTurnOpened={a,b->ids+=a to b})
        val sent=run(ready+opened+done,session).second
        assertEquals(listOf("t" to "r"),ids)
        assertEquals(1,sent.count {it.optString("method")=="turn/start"})
        assertTrue(sent[2].getJSONObject("params").getBoolean("excludeTurns"))
        assertFalse(sent[2].getJSONObject("params").has("dynamicTools"))
        assertThrows(IllegalStateException::class.java){
            run(ready+opened+done,session.copy(previous="wrong",checkpoint=point.copy(thread="wrong")))
        }
    }

    @Test fun missingRolloutFallsBackOnlyBeforeStartingATurn(){
        val session=CodexSession("t",true,checkpoint=CodexCheckpoint("scope","t","prior"))
        val absent="""{"id":2,"error":{"code":-32600,"message":"no rollout found for thread id t"}}"""
        val lines=listOf(ready[0],absent,ready[1].replace("id\":2","id\":3"),
            opened.replace("id\":3","id\":4"),done)
        val sent=run(lines,session).second
        assertEquals(listOf("initialize","initialized","thread/resume","thread/start","turn/start"),
            sent.map {it.optString("method")})
        val params=sent[3].getJSONObject("params")
        assertFalse(params.has("threadId") || params.has("excludeTurns"))
        assertTrue(params.has("dynamicTools"))
        assertThrows(CodexRpcFailure::class.java){
            run(listOf(ready[0],absent.replace("no rollout found","model provider mismatch")),session)
        }
        assertThrows(CodexRpcFailure::class.java){
            run(ready+absent.replace("id\":2","id\":3"),session)
        }
    }

    @Test fun verificationTurnRejectsOldCallbacksAndCannotReplayToolIds(){
        fun call(id:Int,turn:String,call:String)=
            """{"id":$id,"method":"item/tool/call","params":{"threadId":"t","turnId":"$turn","callId":"$call","tool":"read_file","arguments":{"path":"a.txt"}}}"""
        val script=ready+opened+call(41,"r","read-one")+done+
            """{"id":4,"result":{"turn":{"id":"verify"}}}"""+
            call(42,"r","stale")+call(43,"verify","read-one")+call(44,"verify","fresh")+
            """{"method":"turn/completed","params":{"threadId":"t","turn":{"id":"verify","status":"completed"}}}"""
        val writer=StringWriter()
        val rpc=CodexRpc(script.joinToString("\n").reader().buffered(),writer.buffered(),"/work","m")
        val ids=mutableListOf<String>()
        rpc.session=CodexSession(persistent=true,effort="high",onTurnOpened={_,id->ids+=id})
        val transcript=JSONArray().put(msg("user","work"))
        val tools=setOf("read_file")
        fun answer(call:String){
            val step=rpc.step(transcript,tools){}
            assertEquals(call,step.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
            transcript.put(step).put(msg("tool","ok").put("tool_call_id",call).put("aideToolSucceeded",true))
            rpc.step(transcript,tools){}
        }
        answer("read-one")
        transcript.put(msg("user","[AIDE 验收] 重新读取输出"))
        answer("fresh")
        assertEquals(listOf("r","verify"),ids)
        val frames=writer.toString().lineSequence().filter(String::isNotBlank).map(::JSONObject).toList()
        assertEquals(1,frames.count {it.optString("method")=="thread/start"})
        assertEquals(2,frames.count {it.optString("method")=="turn/start" && it.getJSONObject("params").optString("effort")=="high"})
        assertEquals(listOf(42,43),frames.filter {it.has("error")}.map {it.getInt("id")})
        assertEquals(listOf(41,44),frames.filter {it.has("result")}.map {it.getInt("id")})
    }

    @Test fun resumeAndTurnOptions() {
        val (_,sent)=run(ready+opened+done,CodexSession("stored",true,effort="low"))
        assertEquals("thread/resume",sent[2].getString("method"))
        assertEquals("stored",sent[2].getJSONObject("params").getString("threadId"))
        assertEquals("low",sent.last().getJSONObject("params").getString("effort"))
    }
    @Test fun forkDoesNotStartAModelTurn(){
        val (_,sent)=run(ready,CodexSession("stored",true,CodexOperation.Fork,"boundary"))
        assertEquals("thread/fork",sent.last().getString("method"))
        assertEquals("boundary",sent.last().getJSONObject("params").getString("lastTurnId"))
    }
    @Test fun compressionWaitsForItsOwnCompletion(){
        val accepted="""{"id":3,"result":{}}"""
        val started="""{"method":"turn/started","params":{"threadId":"t","turn":{"id":"r"}}}"""
        val compacted="""{"method":"item/completed","params":{"threadId":"t","turnId":"r","item":{"type":"contextCompaction"}}}"""
        val (text,_)=run(ready+listOf(accepted,started,done.replace("\"r\"","\"other\""),compacted,done),CodexSession("t",true,CodexOperation.Compact))
        assertEquals("上下文已压缩",text)
        assertThrows(IllegalStateException::class.java){run(ready+accepted,CodexSession("t",true,CodexOperation.Compact))}
    }
    @Test fun reviewRendersStructuredFinalItem(){
        val review="""{"method":"item/completed","params":{"threadId":"t","turnId":"r","item":{"type":"exitedReviewMode","id":"i","review":"line 42"}}}"""
        val echoed="""{"method":"item/completed","params":{"threadId":"t","turnId":"r","item":{"type":"agentMessage","id":"echo","text":"line 42"}}}"""
        val (text,sent)=run(ready+opened+review+echoed+done,CodexSession(previous="chat",operation=CodexOperation.Review,argument="diff --git"))
        assertEquals("thread/start",sent[2].getString("method"))
        assertTrue(sent[2].getJSONObject("params").getBoolean("ephemeral"))
        assertEquals("line 42",text)
        assertEquals("diff --git",sent.last().getJSONObject("params").getJSONObject("target").getString("instructions"))
    }
    @Test fun progressAndUsageStayOnTheActiveTurn(){
        val plan="""{"method":"turn/plan/updated","params":{"threadId":"t","turnId":"r","plan":[{"step":"检查","status":"inProgress"}]}}"""
        val usage="""{"method":"thread/tokenUsage/updated","params":{"threadId":"t","turnId":"r","tokenUsage":{"last":{"totalTokens":42},"modelContextWindow":1000}}}"""
        val plans=mutableListOf<List<String>>();val counts=mutableListOf<ContextUsage>()
        run(ready+opened+listOf(plan.replace("\"r\"","\"stale\""),plan,usage,done),
            CodexSession(persistent=true,onPlan=plans::add,onUsage=counts::add))
        assertEquals(listOf(listOf("进行中 · 检查")),plans)
        assertEquals(listOf(ContextUsage(42,1000)),counts)
    }
    @Test fun dynamicChecklistWaitsForReviewAndReturnsRejection(){
        val event="""{"id":73,"method":"item/tool/call","params":{"threadId":"t","turnId":"r","tool":"aide_update_plan","callId":"p1","arguments":{"plan":[{"step":"检查","status":"inProgress"}]}}}"""
        val writer=StringWriter()
        val rpc=CodexRpc((ready+opened+event+done).joinToString("\n").reader().buffered(),writer.buffered(),"/work","m")
        rpc.session=CodexSession(persistent=true,onPlan={fail("审批前不应更改清单")})
        val messages=JSONArray(history.toString())
        val call=rpc.step(messages,emptySet()){}.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals(codexPlanTool,call.getJSONObject("function").getString("name"))
        messages.put(msg("tool","拒绝").put("tool_call_id","p1").put("aideToolSucceeded",false))
        rpc.step(messages,emptySet()){}
        val receipt=JSONObject(writer.toString().trim().lines().last())
        assertEquals(73,receipt.getInt("id"))
        assertFalse(receipt.getJSONObject("result").getBoolean("success"))
    }

    @Test fun nativeInteractionToolsAreScopedAndCheckProgress(){
        val tools=agentToolDefinitions(setOf(askUserTool,planTool))
        assertEquals(2,tools.length())
        assertEquals(0,agentToolDefinitions(emptySet()).length())
        val rows=JSONArray("""[{"status":"completed","step":"分析"},{"status":"in_progress","step":"开发"},{"status":"pending","step":"测试"}]""")
        assertEquals(listOf("✓ · 分析","进行中 · 开发","待处理 · 测试"),taskSteps(rows))
        rows.put(rows.getJSONObject(1))
        assertThrows(IllegalArgumentException::class.java){taskSteps(rows)}
    }

    @Test fun clarificationReturnsUserChoiceToTheRequestThatAsked() {
        val event = """{"id":71,"method":"item/tool/call","params":{"threadId":"t","turnId":"r","tool":"aide_ask_user","callId":"q1","arguments":{"question":"选哪项？","options":["甲","乙","甲"]}}}"""
        val writer = StringWriter()
        val rpc = CodexRpc((ready + opened + event + done).joinToString("\n").reader().buffered(),
            writer.buffered(), "/work", "m")
        rpc.session = CodexSession(persistent=true)
        val messages = JSONArray(history.toString())
        val call = rpc.step(messages, emptySet()){}.getJSONArray("tool_calls").getJSONObject(0)
        val prompt = AgentQuestion.from(JSONObject(call.getJSONObject("function").getString("arguments")))
        assertEquals(listOf("甲","乙"),prompt.choices)
        assertTrue(prompt.answer.complete("其他答案"))
        assertFalse(prompt.answer.complete("重复选择"))
        messages.put(msg("tool","其他答案").put("tool_call_id",call.getString("id")).put("aideToolSucceeded",true))
        rpc.step(messages, emptySet()){}
        val requests = writer.toString().lines().filter(String::isNotBlank).map(::JSONObject)
        assertTrue(requests[2].getJSONObject("params").getJSONArray("dynamicTools").toString().contains(askUserTool))
        val receipt = requests.last()
        assertEquals(71,receipt.getInt("id"))
        assertEquals("其他答案",receipt.getJSONObject("result").getJSONArray("contentItems").getJSONObject(0).getString("text"))
    }

    @Test fun reviewScopesPreserveFocusAndExistingCommitCommands() {
        assertEquals(ReviewScope(null,"暂存区","检查并发"),ReviewScope.parse("/review --staged\n检查并发"))
        assertEquals("工作区",ReviewScope.parse("/review --unstaged").layer)
        assertEquals("e092c24",ReviewScope.parse("/review e092c24").commit)
        assertNull(ReviewScope.parse("/review").layer)
        assertThrows(IllegalArgumentException::class.java){ReviewScope.parse("/review --unknown")}
    }

    @Test fun rejectedSteeringKeepsTurnAlive() = kotlinx.coroutines.runBlocking {
        val replies=java.io.PipedWriter()
        val input=java.io.PipedReader(replies).buffered()
        val outgoing=java.io.PipedWriter()
        val requests=java.io.PipedReader(outgoing).buffered()
        val rpc=CodexRpc(input,outgoing.buffered(),"/work","m")
        val running=kotlinx.coroutines.CompletableDeferred<Unit>()
        rpc.session=CodexSession(onStatus={running.complete(Unit)})
        fun reply(line:String){replies.write(line+"\n");replies.flush()}
        val server=launch(kotlinx.coroutines.Dispatchers.IO){
            assertEquals("initialize",JSONObject(requests.readLine()).getString("method"));reply(ready[0])
            assertEquals("initialized",JSONObject(requests.readLine()).getString("method"))
            assertEquals("thread/start",JSONObject(requests.readLine()).getString("method"));reply(ready[1])
            assertEquals("turn/start",JSONObject(requests.readLine()).getString("method"));reply(opened)
            val steer=JSONObject(requests.readLine())
            assertEquals("r",steer.getJSONObject("params").getString("expectedTurnId"))
            reply(JSONObject().put("id",steer.getInt("id")).put("error",JSONObject().put("message","turn changed")).toString())
            val stop=JSONObject(requests.readLine())
            assertEquals("turn/interrupt",stop.getString("method"))
            reply(JSONObject().put("id",stop.getInt("id")).put("result",JSONObject()).toString());reply(done)
        }
        val step=async(kotlinx.coroutines.Dispatchers.IO){rpc.step(history,emptySet()){}}
        try{
            kotlinx.coroutines.withTimeout(5000){
                running.await()
                assertEquals("turn changed",runCatching {rpc.control("turn/steer","more")}.exceptionOrNull()?.message)
                rpc.control("turn/interrupt",null)
                step.await();server.join()
            }
        }finally{replies.close();outgoing.close();input.close();requests.close()}
    }

    @Test fun reviewLinksAreRelativeAndDeduplicated(){
        assertEquals(listOf(ReviewLocation("src/a.kt",2)),
            reviewLocations("src/a.kt:2 and src/a.kt#L2 and /other/b.kt:4 and ../c.kt:5"))
    }

    @Test fun selectionChecksVersionEvenForSameLengthEdits(){
        val file="one\nsecond line\nthree"
        val item=ChatAttachment.capture("src/a.kt",file,4,15)
        assertEquals("src/a.kt · 2–2",item.label)
        assertEquals("a.kt · 2–2",item.displayLabel)
        assertEquals("a.kt · 1–3",ChatAttachment.capture("src/a.kt",file,selection=true).displayLabel)
        assertEquals("a.kt",ChatAttachment.capture("src/a.kt",file).displayLabel)
        assertEquals("second line",item.excerpt(file))
        assertThrows(IllegalStateException::class.java){item.excerpt(file.replace("one","two"))}
    }
}
