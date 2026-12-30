package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToolFamiliesTest {
    private val all=ToolRegistry.catalog.keys
    private fun sample(branch:ActionSpec)=JSONObject().apply {
        if(branch.action!="")put("action",branch.action)
        if(branch.selector!=null)put(branch.selector,branch.value)
        for(name in branch.fields())put(name,if(
            branch.operation in setOf("forget","delete") && name in setOf("description","source","sample","body","text")
        )"" else when(name){
            "name"->"demo"
            "packages"->"git"
            "operation"->"check"
            "line","column","start","count","x","y","endX","endY"->"1"
            "plan"->JSONArray().put(JSONObject().put("step","test").put("status","in_progress"))
            "options"->JSONArray().put("yes")
            "status"->"active"
            "input","sample","spec"->"{}"
            "layout"->""
            else->"test"
        })
    }

    @Test fun everyContractProjectsToItsOwnPermission(){
        assertEquals(45,all.size)
        assertEquals(all,ToolFamilies.byId.keys)
        assertEquals(45,ToolFamilies.all.sumOf {it.ids.size})
        assertEquals(12,ProjectedTools(all).definitions().length())
        for(family in ToolFamilies.all)for(branch in family.branches){
            val args=sample(branch)
            val allowed=ProjectedTools(setOf(branch.legacyId))
            val call=allowed.resolve(family.name,args,"1")
            assertEquals(branch.legacyId,call.legacyId)
            assertEquals(branch.operation,call.args.opt("action"))
            assertEquals(family.name,call.wireName)
            assertEquals("1",call.callId)
            val old=allowed.resolve(branch.legacyId,call.args,"1")
            assertEquals(call.args.toString(),old.args.toString())
            for(mode in ReviewMode.entries){
                val policy=ToolReviewPolicy(mode)
                assertEquals(policy.evaluate(old.legacyId,old.args),policy.evaluate(call.legacyId,call.args))
            }
            assertThrows(InvalidToolBatch::class.java){
                ProjectedTools(all-branch.legacyId).resolve(family.name,args,"2")
            }
            assertThrows(InvalidToolBatch::class.java){
                allowed.resolve(family.name,args.put("approval","yes"),"3")
            }
        }
    }

    @Test fun projectionIsScopedImmutableOrderedAndMeasurable(){
        val ordered=ProjectedTools(all)
        val data=ordered.definitions()
        val text=data.toString()
        data.getJSONObject(0).put("bogus",true)
        assertEquals(text,ProjectedTools(all.reversed().toSet()).definitions().toString())
        assertEquals(0,ProjectedTools(emptySet()).definitions().length())
        assertEquals(all.size,ProjectedTools(all,legacy="*").definitions().length())
        assertEquals(2,ProjectedTools(setOf("git_diff","git_status"),legacy="git").definitions().length())
        assertEquals(1,ProjectedTools(setOf("git_diff","git_status")).definitions().length())
        for(f in ToolFamilies.all){
            val before=ToolRegistry.schema(f.ids).toString().toByteArray().size
            val after=ProjectedTools(f.ids).definitions().toString().toByteArray().size
            println("family-size ${f.name} $before $after")
        }
        val v1=ToolRegistry.schema(all).toString().toByteArray().size
        val v2=text.toByteArray().size
        println("family-size total $v1 $v2")
        assertTrue(v2<v1)
    }

    @Test fun rejectSelectorMismatchAndExtraneousFields(){
        val p=ProjectedTools(setOf("gradle_build","sandbox_inspect","read_lines","list_files",phoneTool))
        val spec=p.definitions().toString()
        assertFalse("lightweight" in spec)
        assertFalse("sandbox_frame" in spec)
        fun reject(name:String,json:String){
            assertThrows(InvalidToolBatch::class.java){p.resolve(name,JSONObject(json),"1")}
        }
        reject("build","{action:compile}")
        reject("build","{action:compile,engine:lightweight}")
        reject("sandbox","{action:observe,output:frame}")
        reject("filesystem","{action:list,command:sh}")
        reject("filesystem","{action:list_root,path:'/'}")
        reject("filesystem","{action:read_lines,path:x,start:'1',count:'201'}")
        reject("filesystem","{action:read_lines,path:x,start:'0',count:'1'}")
        reject("filesystem","{action:move}")
        reject(phoneTool,"{task:open,app:'',display:'0'}")
        reject("unknown","{}")
    }

    @Test fun codexPlanAliasAndInteractionsRespectSessionScope(){
        val session=CodexSession(persistent=true)
        val enabled=ProjectedTools(setOf("read_file"),codex=true,interactions=true)
        val schema=codexToolDefinitions(enabled,session)
        assertEquals(2,schema.length())
        assertTrue("inProgress" in schema.toString())
        val plan=JSONObject("{action:plan,plan:[{step:test,status:in_progress}]}")
        val resolved=enabled.resolve("interaction",plan,"abc")
        assertEquals(codexPlanTool,resolved.legacyId)
        assertEquals("inProgress",resolved.args.getJSONArray("plan").getJSONObject(0).getString("status"))
        assertEquals(codexPlanTool,enabled.resolve(codexPlanTool,resolved.args,"x").legacyId)
        assertThrows(InvalidToolBatch::class.java){ProjectedTools(emptySet(),codex=true).resolve("interaction",plan,"abc")}
        plan.getJSONArray("plan").put(JSONObject("{step:other,status:inProgress}"))
        assertThrows(InvalidToolBatch::class.java){enabled.resolve("interaction",plan,"abc")}
    }

    @Test fun rejectWholeBatchAndNeverReplayAnId(){
        val resolver=ToolBatchResolver(ProjectedTools(all))
        val call=JSONObject().put("id","once").put("function",JSONObject().put("name","filesystem")
            .put("arguments","{\"action\":\"write\",\"path\":\"x\",\"content\":\"abc\"}"))
        val batch=JSONObject().put("tool_calls",JSONArray().put(call).put(call))
        assertThrows(InvalidToolBatch::class.java){resolver.resolve(batch)}
        batch.getJSONArray("tool_calls").remove(1)
        val before=batch.toString()
        assertEquals("write_file",resolver.resolve(batch)!!.single().legacyId)
        assertEquals(before,batch.toString())
        assertThrows(InvalidToolBatch::class.java){resolver.resolve(batch)}
    }

    @Test fun revocationAndFallbackDoNotChangePrivileges(){
        val restricted=ProjectedTools(all,true,interactions=true,denied="read_file,write_file,aide_ask_user,terminal_command")
        for(name in listOf("read_file","read_lines","search_source","git_diff","replace_at","terminal_command",termuxPackagesTool,askUserTool)){
            assertFalse(name,restricted.acceptsWire(name))
        }
        assertThrows(InvalidToolBatch::class.java){restricted.resolve("filesystem",JSONObject("{action:read,path:a}"),"r")}
        assertThrows(InvalidToolBatch::class.java){restricted.resolve("read_file",JSONObject("{path:a}"),"r")}
        val legacy=ProjectedTools(setOf("read_file","git_status"),legacy="filesystem")
        assertTrue(legacy.acceptsWire("read_file"))
        assertFalse(legacy.acceptsWire("filesystem"))
        assertFalse(legacy.acceptsWire("write_file"))
        assertEquals("read_file git(status)",legacy.instructions("read_file git_status"))
        val projected=ProjectedTools(setOf("read_file","git_status"))
        assertTrue(projected.acceptsWire("filesystem"))
        assertNotEquals(legacy.definitions().toString(),projected.definitions().toString())
    }

    @Test fun rejectUnlistedPackagesAndInvalidShellCalls(){
        val scope=ProjectedTools(setOf(termuxPackagesTool))
        assertThrows(InvalidToolBatch::class.java){scope.resolve("shell",JSONObject("{action:execute,command:test}"),"q")}
        assertThrows(InvalidToolBatch::class.java){scope.resolve("shell",JSONObject("{action:packages,operation:install,packages:'--help'}"),"q")}
        assertThrows(InvalidToolBatch::class.java){scope.resolve("shell",JSONObject("{action:packages,operation:delete,packages:git}"),"q")}
    }

    @Test fun rejectNestedInputAndDiscardedPayloads(){
        val scope=ProjectedTools(all)
        fun reject(name:String,raw:String)=assertThrows(InvalidToolBatch::class.java){
            scope.resolve(name,JSONObject(raw),"example")
        }
        reject("knowledge","{action:forget,key:test,text:extra}")
        reject("knowledge","{action:skill_create,name:Demo,body:a,description:b}")
        reject("python","{action:delete,name:demo,description:'',source:code,sample:''}")
        reject("python","{action:call,name:demo,input:'[]'}")
        reject("python","{action:call,name:demo,input:'{}{}'}")
        reject("interaction","{action:checkpoint,status:active,progress:done,next:''}")
    }

    @Test fun strictEndpointUsesOnlyClosedAuthorizedContracts(){
        assertTrue(rejectedFunctionSchema("invalid_function_parameters"))
        assertTrue(rejectedFunctionSchema("Invalid schema for function filesystem"))
        assertFalse(rejectedFunctionSchema("invalid tool call id"))
        val scope=ProjectedTools(setOf("read_file","list_files","write_file"),denied="write_file")
        val definitions=scope.strictDefinitions()
        assertEquals(2,definitions.length())
        for(i in 0 until definitions.length()){
            val fn=definitions.getJSONObject(i).getJSONObject("function")
            assertTrue(fn.getBoolean("strict"))
            assertTrue(fn.getString("name") in scope)
            val params=fn.getJSONObject("parameters")
            assertFalse(params.getBoolean("additionalProperties"))
            assertEquals(params.getJSONObject("properties").length(),params.getJSONArray("required").length())
        }
        assertEquals(1,scope.definitions().length())
    }
}
