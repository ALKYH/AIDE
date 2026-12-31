package com.alky.aide

import kotlinx.coroutines.*
import com.alky.aide.engine.TaskStage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentLoopTest {
    private val enabled=setOf("read_file","write_file","list_files",pythonTool)
    private fun batch(vararg ids:String)=JSONObject().put("role","assistant").put("tool_calls",
        JSONArray(ids.map {id->JSONObject().put("id",id).put("function",JSONObject()
            .put("name","filesystem").put("arguments","{\"action\":\"list\"}"))}))
    private fun history()=JSONArray().put(msg("user","verify"))
    private fun JSONArray.last()=getJSONObject(length()-1)

    @Test fun stdoutIsDataAcrossEngines()=runBlocking {
        for(protocol in AgentProtocol.entries)for(output in listOf("失败：0 项","用户已拒绝","", "退出码 1")){
            val history=history()
            val local=protocol==AgentProtocol.Local
            val loop=AgentLoop(history,protocol,if(local)null else ProjectedTools(enabled,protocol==AgentProtocol.Codex))
            var requests=0
            val answer=loop.run(infer={
                if(requests++==0){
                    if(local)call(pythonTool,JSONObject().put("code","print(1)"))
                    else call("python",JSONObject().put("action","execute").put("code","print(1)"))
                }else{
                    val result=it.last()
                    assertEquals(output,result.getString("content"))
                    assertEquals(it.getJSONObject(1).getJSONArray("tool_calls").getJSONObject(0).getString("id"),
                        result.getString("tool_call_id"))
                    if(protocol==AgentProtocol.Native)assertEquals(3,result.length())
                    else assertTrue(result.getBoolean("aideToolSucceeded"))
                    reply("verified")
                }
            }){call->
                assertEquals(pythonTool,call.tool.legacyId)
                ToolReply(ToolResult.success(output))
            }
            assertEquals(2,requests)
            assertEquals("verified",(answer as TurnEnd.Answer).message.getString("content"))
        }
    }

    @Test fun invalidBatchDoesNotPartiallyExecuteAndDuplicateIdsNeverReplay()=runBlocking {
        val history=history()
        val responses=listOf(batch("a","a"),batch("a","b"),batch("a"),reply("ok"))
        val calls=mutableListOf<String>()
        var step=0
        var repairs=0
        AgentLoop(history,AgentProtocol.Native,ProjectedTools(enabled)).run(
            infer={responses[step++]},repair={repairs++}
        ){call->
            calls+=call.tool.callId
            assertTrue(call.familyBatch)
            ToolReply(ToolResult.success("ok"))
        }
        assertEquals(2,repairs)
        assertEquals(listOf("a","b"),calls)
        assertEquals(7,history.length())
    }

    @Test fun repairIsBoundedAndCodexDoesNotReplayInvalidBatches()=runBlocking {
        for(codex in listOf(false,true)){
            var count=0
            val protocol=if(codex)AgentProtocol.Codex else AgentProtocol.Native
            val error=runCatching {
                AgentLoop(history(),protocol,ProjectedTools(enabled,codex)).run(
                    infer={count++;batch("same","same")}){error("not authorized")}
            }.exceptionOrNull()
            assertTrue(error is InvalidToolBatch)
            assertEquals(if(codex)1 else 2,count)
        }
    }

    @Test fun routesCannotCallEvenAnAvailableTool()=runBlocking {
        for(protocol in AgentProtocol.entries){
            var invoked=false
            val history=history()
            val result=runCatching {
                AgentLoop(history,protocol,null,route=true).run(infer={call("list_files")}){
                    invoked=true
                    ToolReply(ToolResult.success("unexpected"))
                }
            }
            assertTrue(result.isFailure)
            assertFalse(invoked)
            assertEquals(1,history.length())
        }
    }

    @Test fun steeringInABatchKeepsFirstReceiptAndSkipsRemainingWork()=runBlocking {
        val guidance=TurnGuidance()
        val history=history()
        var requests=0
        val invoked=mutableListOf<String>()
        AgentLoop(history,AgentProtocol.Native,ProjectedTools(enabled),guidance=guidance).run(
            infer={if(requests++==0)batch("first","second") else reply("ok")}
        ){call->
            invoked+=call.tool.callId
            guidance.insert("改为只读")
            ToolReply(ToolResult.success("saved"))
        }
        assertEquals(listOf("first"),invoked)
        assertEquals("saved",history.getJSONObject(2).getString("content"))
        assertEquals("second",history.getJSONObject(3).getString("tool_call_id"))
        assertTrue(history.getJSONObject(4).getString("content").contains("改为只读"))
    }

    @Test fun typedFailuresPermitExplicitRecoveryWithoutReplayingACall()=runBlocking {
        val history=history()
        var count=0
        AgentLoop(history,AgentProtocol.Codex,ProjectedTools(enabled,true)).run(infer={
            when(count++){
                0->batch("1")
                1->{assertFalse(it.last().getBoolean("aideToolSucceeded"));batch("2")}
                else->{assertTrue(it.last().getBoolean("aideToolSucceeded"));reply("done")}
            }
        }){call->
            ToolReply(if(call.tool.callId=="1")ToolResult.exception(IllegalStateException("io"))
                else ToolResult.success("用户已拒绝"))
        }
        assertEquals(3,count)
    }

    @Test fun cancellationAndDirectStopsNeverRequestAnotherStep()=runBlocking {
        for(cancel in listOf(false,true)){
            var count=0
            val result=runCatching {
                AgentLoop(history(),AgentProtocol.Native,ProjectedTools(enabled)).run(infer={batch("first","second")}){
                    count++
                    if(cancel)ToolResult.exception(CancellationException())
                    ToolReply(ToolResult.denied("skipped"),endTurn=true)
                }
            }
            if(cancel)assertTrue(result.exceptionOrNull() is CancellationException)
            else assertEquals(TaskStage.Cancelled,result.getOrThrow().stage())
            assertEquals(1,count)
        }
    }

    @Test fun repeatedLocalIdsAreRejectedBeforeRunningAgain()=runBlocking {
        var count=0
        val message=call("list_files")
        val error=runCatching {
            AgentLoop(history(),AgentProtocol.Local,null).run(infer={message}){
                check(++count==1)
                ToolReply(ToolResult.success("ok"))
            }
        }.exceptionOrNull()
        assertEquals(1,count)
        assertTrue(error is InvalidToolBatch)
    }

    @Test fun completionDoesNotDependOnTheNextUiState(){
        val end=TurnEnd.Answer(reply("done"))
        assertEquals(TaskStage.Completed,end.stage())
        for(status in GoalStatus.entries)assertEquals(
            if(status==GoalStatus.Complete)TaskStage.Completed else TaskStage.Interrupted,end.stage(status))
        assertEquals(TaskStage.Failed,TurnEnd.Direct(ToolResult.failure("failed")).stage())
        assertEquals(TaskStage.Cancelled,TurnEnd.Direct(ToolResult.denied("no")).stage())
    }

    @Test fun offlineFailureCannotAdvanceOrReportSuccess()=runBlocking {
        for(result in listOf(ToolResult.failure("missing"),ToolResult.denied("refused"))){
            var requests=0
            val history=history()
            val end=AgentLoop(history,AgentProtocol.Local,null).run(infer={
                check(++requests==1)
                call("read_file",JSONObject().put("path","missing.txt"))
            }){ToolReply(result)}
            assertEquals(1,requests)
            assertEquals(if(result.status==ToolStatus.Denied)TaskStage.Cancelled else TaskStage.Failed,end.stage())
            assertFalse(history.getJSONObject(2).getBoolean("aideToolSucceeded"))
            assertEquals("assistant",history.last().getString("role"))
        }
    }

    @Test fun checkpointCannotInvalidateTheRemainderOfABatch(){
        val resolver=ToolBatchResolver(ProjectedTools(enabled+goalCheckpointTool))
        val point=call("interaction",JSONObject().put("action","checkpoint").put("progress","checked")
            .put("next","").put("status","complete")).getJSONArray("tool_calls").getJSONObject(0)
        val read=batch("a").getJSONArray("tool_calls").getJSONObject(0)
        fun answer(a:JSONObject,b:JSONObject)=JSONObject().put("tool_calls",JSONArray().put(a).put(b))
        assertThrows(InvalidToolBatch::class.java){resolver.resolve(answer(point,read))}
        assertEquals(listOf("list_files",goalCheckpointTool),resolver.resolve(answer(read,point))!!.map {it.legacyId})
    }

    @Test fun explicitDenialAndExitCodesHaveIndependentSemantics(){
        val denied=ToolResult.exception(ToolDenied("已拒绝"))
        assertEquals(ToolStatus.Denied,denied.status)
        assertFalse(ToolReply(denied).message("id",AgentProtocol.Local).getBoolean("aideToolSucceeded"))
        assertTrue(ToolResult.shell(0,"失败：").ok)
        val result=ToolResult.shell(9,"ok")
        assertEquals(9,result.exitCode)
        assertFalse(result.ok)
        assertEquals(result,ToolResult.exception(assertThrows(ToolFailed::class.java){result.requireSuccess()}))
        assertFalse(ToolResult.success("").withPhone(PhoneReceipt.failed("取消")).ok)
    }
}
