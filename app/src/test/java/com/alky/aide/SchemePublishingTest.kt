package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SchemePublishingTest {
    private val sample=publishSchemeDescription.substringAfter("e.g. ").substringBefore(". Use a new")
    private val args=JSONObject().put("spec",sample)
    private val plan=schemeProposal(args,null)

    @Test fun codexRegistersTheSameToolAndAcknowledgesOnlyTheMatchingPublication(){
        fun event(id:Int,obj:JSONObject)=JSONObject().put("id",id).put("result",obj)
        val callback=JSONObject().put("id",74).put("method","item/tool/call").put("params",
            JSONObject().put("threadId","t").put("turnId","r").put("tool",publishSchemeTool)
                .put("callId","publish-1").put("arguments",args))
        val done="""{"method":"turn/completed","params":{"threadId":"t","turn":{"id":"r","status":"completed"}}}"""
        val lines=listOf(event(1,JSONObject()),event(2,JSONObject("""{"thread":{"id":"t"}}""")),
            event(3,JSONObject("""{"turn":{"id":"r"}}""")),callback,done)
        val out=java.io.StringWriter()
        val rpc=CodexRpc(lines.joinToString("\n").reader().buffered(),out.buffered(),"/work","m")
        rpc.session=CodexSession(persistent=true)
        val history=JSONArray().put(msg("user","生成工具链"))
        val tools=setOf(publishSchemeTool)
        val call=rpc.step(history,tools){}.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals(plan,schemeProposal(JSONObject(call.getJSONObject("function").getString("arguments")),null))
        history.put(msg("tool","已发布").put("tool_call_id",call.getString("id")).put("aideToolSucceeded",true))
        rpc.step(history,tools){}
        val requests=out.toString().trim().lines().map(::JSONObject)
        assertTrue(requests[2].getJSONObject("params").getJSONArray("dynamicTools").toString().contains(publishSchemeTool))
        assertEquals(74,requests.last().getInt("id"))
        assertTrue(requests.last().getJSONObject("result").getBoolean("success"))
    }

    @Test fun validToolExamplePublishesWithoutRunningOrOverwriting(){
        val result=preparePublication("[]",plan)
        assertEquals(plan,schemeCatalog(result.after).last())
        assertTrue(result.preview().contains("\"npm\" \"test\""))
        assertFalse(result.replacing)
        assertThrows(IllegalArgumentException::class.java){preparePublication(result.after,plan)}
        assertThrows(IllegalArgumentException::class.java){preparePublication(result.after,plan.copy(id="other"))}
        assertThrows(IllegalArgumentException::class.java){preparePublication("[]",plan.copy(id="node"))}
        assertThrows(IllegalArgumentException::class.java){preparePublication("[]",plan,plan.id)}
        val max=JSONArray(List(24){plan.copy(id="p-$it",name="Test $it").json()}).toString()
        assertThrows(IllegalArgumentException::class.java){preparePublication(max,plan)}
    }

    @Test fun redesignDoesNotReplaceChangedBaseOrBuiltins(){
        val native=JSONObject().put("spec",JSONObject().put("ui",JSONObject(sample).getJSONObject("ui")))
        val node=builtinSchemes.first {it.id=="node"}
        val fork=schemeProposal(native,node)
        val publication=preparePublication("[]",fork,base=node)
        assertEquals("my-node",fork.id)
        assertEquals(node.steps,fork.steps)
        assertEquals(node,schemeCatalog(publication.after).single {it.id=="node"})
        val next=schemeProposal(native,fork)
        val refreshed=preparePublication(publication.after,next,fork.id,fork)
        assertTrue(refreshed.replacing)
        assertFalse(refreshed.resetOptions)
        val changed=JSONArray().put(fork.copy(name="Renamed").json()).toString()
        assertThrows(IllegalArgumentException::class.java){preparePublication(changed,next,fork.id,fork)}
        assertThrows(IllegalArgumentException::class.java){schemeProposal(args,node)}
        assertThrows(IllegalArgumentException::class.java){schemeProposal(native,builtinSchemes.first())}
    }

    @Test fun malformedOrIncompleteProposalDoesNotPublish(){
        for(spec in listOf("{}",plan.copy(ui=null).json(),sample+" extra",plan.copy(outputs=listOf("../tmp")).json())){
            assertTrue(runCatching {schemeProposal(JSONObject().put("spec",spec),null)}.isFailure)
        }
        assertThrows(IllegalArgumentException::class.java){schemeProposal(args.put("run",true),null)}
    }

    @Test fun mixedBatchRejectedInPreflightAndRulesApply(){
        fun fn(id:String,name:String)=JSONObject().put("id",id)
            .put("function",JSONObject().put("name",name).put("arguments",args.toString()))
        val calls=JSONArray().put(fn("1","read_file")).put(fn("2",publishSchemeTool))
        assertThrows(InvalidToolBatch::class.java){nativeToolArguments(msg("assistant","").put("tool_calls",calls))}
        val policy=ToolReviewPolicy()
        val normal=policy.evaluate(publishSchemeTool,args)
        assertEquals(ReviewEffect.Ask,normal.effect)
        assertFalse(normal.canRemember)
        assertEquals(ReviewEffect.Block,policy.copy(mode=ReviewMode.ReadOnly).evaluate(publishSchemeTool,args).effect)
        assertEquals(ReviewEffect.Block,policy.copy(tools=mapOf(publishSchemeTool to ToolRule.Block))
            .evaluate(publishSchemeTool,args,access=ExecutionAccess.Full).effect)
        assertFalse(publishSchemeTool in permittedTools(setOf(publishSchemeTool),AgentMode.PLAN,null))
    }
}
