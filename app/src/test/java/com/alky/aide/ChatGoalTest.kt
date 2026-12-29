package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class ChatGoalTest {
    private fun task()=GoalRun(ChatGoal("test",budget=9000)){}
    private fun step(progress:String,status:String="active")=JSONObject()
        .put("progress",progress).put("next","verify").put("status",status)

    @Test fun progressMustBeConcreteAndNotRepeated(){
        val run=task()
        assertThrows(IllegalArgumentException::class.java){run.checkpoint(step(" "))}
        run.checkpoint(step("created"))
        assertTrue(run.continueAfterReply())
        run.checkpoint(step("checked"))
        run.checkpoint(step("created"))
        assertFalse(run.active)
        assertFalse(run.continueAfterReply())
        assertThrows(IllegalStateException::class.java){run.checkpoint(step("not allowed","complete"))}
        assertTrue("checked" in run.current.progress)
    }

    @Test fun restartCannotResumeOrReviveAnOldGoal(){
        val run=task()
        run.account(71,false)
        assertEquals(GoalStatus.Paused,ChatGoal.decode(run.current.encode())!!.status)
        run.checkpoint(step("verified","complete"))
        val stored=ChatGoal.decode(run.current.encode())!!
        assertEquals(GoalStatus.Complete,stored.status)
        assertEquals(71L,stored.edit("test",80).used)
        assertEquals(0L,stored.edit("different",80).used)
        assertEquals("",stored.edit("different",80).progress)
        assertFalse(run.continueAfterReply())
    }

    @Test fun budgetUsesCumulativeCostsAndCountsUnicodeCharacters(){
        val start=ChatGoal("test",budget=200,used=100)
        val run=GoalRun(start){}
        run.account(50,false)
        run.account(50,false)
        assertEquals(150L,run.current.used)
        run.account(100,true)
        assertEquals(GoalStatus.Limited,run.current.status)
        assertThrows(IllegalArgumentException::class.java){GoalRun(run.current){}}
        assertEquals(GoalStatus.Ready,run.current.edit("test",500).status)
        assertThrows(IllegalArgumentException::class.java){start.edit("a".repeat(4001),null)}
        assertEquals(8000,start.edit("🙂".repeat(4000),1).objective.length)
    }

    @Test fun nativeCountersAreScopedAndDoNotDoubleCountOrReactivate(){
        val run=task()
        run.attach("t",0)
        run.account(9999,false)
        val active=JSONObject(goal("active")).put("tokensUsed",321)
        run.sync(JSONObject(active.toString()).put("threadId","other"))
        assertEquals(0L,run.current.used)
        run.sync(active)
        run.checkpoint(step("checked","complete"))
        run.sync(active)
        assertEquals(321L,run.current.used)
        assertEquals(GoalStatus.Complete,run.current.status)
        assertFalse(run.continueAfterReply())
    }

    private val ready=listOf("""{"id":1,"result":{}}""","""{"id":2,"result":{"thread":{"id":"t"}}}""",
        """{"id":3,"result":{"turn":{"id":"r"}}}""")
    private val done="""{"method":"turn/completed","params":{"threadId":"t","turn":{"id":"r","status":"completed"}}}"""
    private fun goal(state:String)="""{"threadId":"t","objective":"test","status":"$state","tokensUsed":0}"""
    private fun response(id:Int,state:String)=JSONObject().put("id",id)
        .put("result",JSONObject().put("goal",JSONObject(goal(state)))).toString()
    private fun wire(run:GoalRun,events:List<String>):List<JSONObject>{
        val output=StringWriter()
        val rpc=CodexRpc((ready+events).joinToString("\n").reader().buffered(),output.buffered(),"/work","model")
        rpc.session=CodexSession(persistent=true,goal=run)
        rpc.step(JSONArray().put(msg("user","test")),setOf(goalCheckpointTool)){}
        return output.toString().trim().lines().map(::JSONObject)
    }

    @Test fun nativeContinuationConsumesServerTurnAndReturnsOnlyAtTerminalState(){
        val run=task()
        val start="""{"method":"turn/started","params":{"threadId":"t","turn":{"id":"r2"}}}"""
        val sent=wire(run,listOf(response(4,"active"),done,start,response(5,"active"),
            """{"method":"thread/goal/updated","params":{"threadId":"t","turnId":null,"goal":{"threadId":"t","objective":"test","status":"complete","tokensUsed":0}}}""",
            done.replace("\"r\"","\"r2\""),response(6,"complete")))
        val methods=sent.map {it.getString("method")}
        assertEquals(1,methods.count {it=="turn/start"})
        assertTrue(methods.indexOf("turn/start")<methods.indexOf("thread/goal/set"))
        assertEquals("user",sent[4].getJSONObject("params").getString("origin"))
        assertTrue(run.native)
        assertEquals(GoalStatus.Complete,run.current.status)
    }

    @Test fun disabledServerFallsBackWithinTheSameTurnButOtherFailuresAreNotRetried(){
        val disabled="""{"id":4,"error":{"code":-32600,"message":"goals feature is disabled"}}"""
        val run=task()
        val sent=wire(run,listOf(disabled,done))
        assertFalse(run.native)
        assertEquals(1,sent.count {it.optString("method")=="turn/start"})
        assertThrows(CodexRpcFailure::class.java){wire(task(),listOf(disabled.replace("goals feature is disabled","database busy")))}
    }

    @Test fun serverClearEndsWaitingWithoutReactivatingOrWritingToADeletedGoal(){
        val event="""{"method":"thread/goal/cleared","params":{"threadId":"t"}}"""
        val run=task()
        val sent=wire(run,listOf(response(4,"active"),done,event,response(5,"active")))
        assertEquals(GoalStatus.Paused,run.current.status)
        assertEquals(1,sent.count {it.optString("method")=="thread/goal/set"})
        val missing=task()
        wire(missing,listOf(response(4,"active"),done,"""{"id":5,"result":{"goal":null}}"""))
        assertEquals(GoalStatus.Paused,missing.current.status)
    }

    @Test fun managementChecksIdentityAndNeverRunsTheModel(){
        val old=ChatGoal("test",nativeThread="t")
        val calls=mutableListOf<String>()
        GoalMutation(old,null).apply {name,params->
            calls.add(name)
            assertEquals("t",params.getString("threadId"))
            if(calls.size==1)JSONObject().put("goal",JSONObject(goal("paused")))
            else JSONObject().put("cleared",true)
        }
        assertEquals(listOf("thread/goal/get","thread/goal/clear"),calls)
        assertThrows(IllegalStateException::class.java){
            GoalMutation(old,null).apply {_,_->JSONObject().put("goal",JSONObject(goal("active")).put("objective","different"))}
        }
    }
}
