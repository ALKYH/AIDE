package com.alky.aide

import com.alky.aide.engine.FileSignal
import com.alky.aide.engine.TaskStage
import com.alky.aide.engine.WorkEvent
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TurnProgressTest {
    private fun tool(id: String, args: JSONObject = JSONObject()) = ResolvedCall(id,args,"unique",id,"",1)
    private fun answer(text: String) = msg("assistant",text)
    private fun batch(n: Int) = answer("").put("tool_calls",JSONArray().put(JSONObject().put("id","c$n")
        .put("function",JSONObject().put("name","filesystem").put("arguments","{\"action\":\"list\"}"))))

    @Test fun globalAttachmentRequiresReadAndInspectAndCannotGrantRootOrFolders(){
        val global=AgentContext("",false,false,deviceProject=true)
        val enabled=setOf("read_file","write_file",inspectApkTool,"list_files")
        fun grants(ids:Set<String> = enabled, folder:Boolean=false, upload:Boolean=true, apk:Boolean=true)=
            global.chatGrants(ids,AgentMode.EXECUTE,null,folder,false,true,upload,apk)
        assertEquals(setOf("read_file",inspectApkTool),grants())
        assertFalse(inspectApkTool in grants(enabled-"read_file"))
        assertFalse(inspectApkTool in grants(enabled-inspectApkTool))
        assertFalse(inspectApkTool in grants(folder=true))
        assertFalse(inspectApkTool in grants(upload=false))
        assertFalse(inspectApkTool in grants(apk=false))
        assertNull(apkAttachmentName("/input/../foo.apk"))
        assertNull(apkAttachmentName("/input/dir/foo.apk"))
        assertNull(apkAttachmentName("/input/foo.txt"))
        assertNull(apkAttachmentName("foo.apk"))
        assertEquals("a b.apk",apkAttachmentName("/input/a b.apk"))
    }

    @Test fun namedDeliverablesAreConservative() {
        assertEquals(listOf(Deliverable("out/demo.apk","新 名称")), Deliverable.from(
            "应用名改为“新 名称”。请另存为 " + 96.toChar() + "out/demo.apk" + 96.toChar() + "，原件保留。"))
        assertEquals("Sample",Deliverable.from("桌面显示名有误，应为 Sample。修好后保存为 x.apk。").single().label)
        assertEquals("x.json",Deliverable.from("Save as x.json.").single().path)
        for(request in listOf("如何写入 x.md","查看 x.md","请不要生成 out.apk","新建 ../foo.md","do not write b.txt"))
            assertTrue(request,Deliverable.from(request).isEmpty())
    }

    @Test fun userFacingLabelMustActuallyMatchNotServiceOrSuccessText() = runBlocking {
        val progress=TurnProgress("应用名改为 Sample。请另存为 demo.apk",setOf(inspectApkTool),events={
            listOf(WorkEvent("demo.apk",FileSignal.Created,null,4))
        })
        val result=ToolReply(ToolResult.success("verified Sample"))
        progress.observe(tool("run_python"),result)
        assertNotNull(progress.missing())
        progress.observe(tool(inspectApkTool),result.copy(fact=ArtifactFact("demo.apk","Other")))
        assertNotNull(progress.missing())
        progress.observe(tool(inspectApkTool),result.copy(fact=ArtifactFact("demo.apk","Sample",setOf("Other"))))
        assertNotNull(progress.missing())
        progress.observe(tool(inspectApkTool),result.copy(fact=ArtifactFact("demo.apk","Sample",setOf("Sample"))))
        assertNull(progress.missing())
        assertTrue(ArtifactFact("x.apk","Main",linkedSetOf("Main","Shortcut")).matches("Main"))
        assertFalse(ArtifactFact("x.apk","Main",linkedSetOf("Old","Main")).matches("Main"))
    }

    @Test fun missingEvidenceGetsOneReviewAcrossEnginesWithoutPublishingFalseCompletion() = runBlocking {
        for (protocol in listOf(AgentProtocol.Codex,AgentProtocol.Native)) {
            val progress=TurnProgress("另存为 output.zip",setOf("write_file"))
            var requests=0
            val seen=mutableListOf<String>()
            val end=AgentLoop(JSONArray().put(msg("user","goal")),protocol,null,progress=progress).run(
                infer={messages->
                    if(requests++>0)assertTrue(messages.getJSONObject(messages.length()-1).getString("content").startsWith("[AIDE 验收]"))
                    answer("已完成，output.zip")
                },onAnswer={m,_->seen+=m.getString("content")}
            ){error("no call")}
            assertEquals(TaskStage.Interrupted,end.stage())
            assertEquals(2,requests)
            assertTrue(seen.single().startsWith("未完成"))
            assertFalse(seen.single().contains("已完成"))
        }
    }

    @Test fun denialDoesNotReopenReviewAndChangedOutputsDoNotLoop()=runBlocking {
        val p=TurnProgress("请输出为 a.txt",setOf("write_file"))
        p.observe(tool("write_file"),ToolReply(ToolResult.denied("no")))
        assertFalse(p.mayRepair())
        repeat(2400){p.observe(tool("read_file"),ToolReply(ToolResult.success(it.toString())))}
        assertNull(p.stopped)
        repeat(6){p.observe(tool("read_file"),ToolReply(ToolResult.success("unchanged")))}
        assertNotNull(p.stopped)
        p.redirect()
        assertNull(p.stopped)
    }

    @Test fun longTurnRetainsGoalAndRecentGroupsAcrossGuidance()=runBlocking {
        val h=JSONArray().put(msg("system","rules")).put(msg("user","goal"))
        val p=TurnProgress("goal",setOf("list_files"))
        var n=0
        val end=AgentLoop(h,AgentProtocol.Native,ProjectedTools(setOf("list_files")),progress=p,windowChars=2300).run(
            infer={
                assertEquals("goal",it.getJSONObject(1).getString("content"))
                if(n==1200)answer("done") else batch(n++)
            },afterBatch={
                if(n%17==0)h.put(msg("user","updated $n"))
            }){ToolReply(ToolResult.success("data $n"+"x".repeat(150)))}
        assertEquals(TaskStage.Completed,end.stage())
        assertEquals(1200,p.count)
        assertTrue(h.length().toString(),h.length()<24)
        assertEquals(1,(0 until h.length()).count {h.getJSONObject(it).optString("content").startsWith("[AIDE 运行摘要]")})
        for(i in 0 until h.length())if(h.getJSONObject(i).optString("role")=="tool")
            assertEquals(h.getJSONObject(i).getString("tool_call_id"),
                h.getJSONObject(i-1).getJSONArray("tool_calls").getJSONObject(0).getString("id"))
    }

    @Test fun contextRejectionCanShortenPriorHistoryButNotUserInput()=runBlocking{
        val prompt=nativeHistoryPrefix+"goal".repeat(1200)
        val past=previousConversation("x".repeat(8000)+"latest",false)
        val history=JSONArray().put(msg("system","rules")).put(msg("user",past)).put(msg("user",prompt))
        var calls=0
        AgentLoop(history,AgentProtocol.Native,null).run(infer={h->
            assertEquals(prompt,h.getJSONObject(2).getString("content"))
            assertEquals("rules",h.getJSONObject(0).getString("content"))
            if(calls++==0)throw ContextRejected()
            val prior=h.getJSONObject(1).getString("content")
            assertTrue(prior.length<past.length && prior.endsWith("latest"))
            answer("ok")
        }){error("No action expected")}
        assertEquals(2,calls)
        val pending=TurnProgress("",emptySet(),currentPlan={listOf("✓ · done-step","待处理 · later","进行中 · next-step")})
        val summary=pending.summary()
        assertTrue(summary.contains("next-step") && !summary.contains("done-step"))
        assertTrue(summary.indexOf("next-step")<summary.indexOf("later"))
    }

    @Test fun contextRejectionShrinksOnlyCompletedBatchesWithoutReplayingTools()=runBlocking {
        val h=JSONArray().put(msg("system","private rules")).put(msg("user","objective"))
        var requests=0
        var actions=0
        var before=0
        AgentLoop(h,AgentProtocol.Native,ProjectedTools(setOf("list_files")),progress=TurnProgress("objective",emptySet())).run(
            infer={messages->
                when(requests++){
                    0->batch(1)
                    1->batch(2)
                    2->{before=messages.toString().length;throw ContextRejected()}
                    else->{
                        assertTrue(messages.toString().length<before)
                        assertTrue(messages.toString().contains("objective"))
                        assertEquals("c2",messages.getJSONObject(messages.length()-1).getString("tool_call_id"))
                        answer("ok")
                    }
                }
            }){actions++;ToolReply(ToolResult.success("record $actions "+"x".repeat(6000)))}
        assertEquals(4,requests)
        assertEquals(2,actions)
        assertTrue(rejectedContext("context_length_exceeded"))
        assertFalse(rejectedContext("stream_options rejected"))
        var attempts=0
        val err=runCatching {
            AgentLoop(JSONArray().put(msg("user","goal")),AgentProtocol.Native,null).run(
                infer={attempts++;throw ContextRejected()}){error("no call")}
        }
        assertTrue(err.exceptionOrNull() is ContextRejected)
        assertEquals(1,attempts)
    }

    @Test fun unchangedProtectedFilesCannotMasqueradeAsNewWork()=runBlocking {
        val p=TurnProgress("创建 output.txt",setOf("read_file"),priorFacts=setOf("output.txt"))
        assertNotNull(p.missing())
        p.observe(tool("read_file",JSONObject().put("path","output.txt")),ToolReply(ToolResult.success("observed")))
        assertNull(p.missing())
        val resumed=TurnProgress("创建 result.txt",setOf(pythonTool),priorFacts=setOf("result.txt"))
        resumed.verifiedRead("a.txt")
        assertNotNull(resumed.missing())
        resumed.verifiedRead("./result.txt")
        assertNull(resumed.missing())
        val denied=tool("write_file",JSONObject().put("path","a"))
        p.observe(denied,ToolReply(ToolResult.denied("no")))
        assertNotNull(p.guard(denied))
    }

    @Test fun requestedChecksUseRealProjectedToolsAndNeverGuessOrReplay()=runBlocking {
        val tools=setOf("read_file","write_file",inspectApkTool)
        val prompt="应用名应为 Demo。请另存为 output.apk 并核验"
        for(codex in listOf(false,true))for(legacy in listOf("","*")){
            val history=JSONArray().put(msg("user",prompt))
            val paths=mutableListOf<String>()
            val events=mutableListOf<WorkEvent>()
            val progress=TurnProgress(prompt,tools,{events},selectedApks=setOf("/input/a.apk"),
                outputVersions={events.associate {e->e.path to 1L}})
            var step=0
            val projected=ProjectedTools(tools,codex,legacy)
            val end=AgentLoop(history,if(codex)AgentProtocol.Codex else AgentProtocol.Native,projected,
                progress=progress).run(infer={messages->
                if(step++==0){
                    assertEquals(prompt,messages.getJSONObject(messages.length()-1).getString("content"))
                    assertTrue(messages.getJSONObject(0).getString("content").contains("Before"))
                    val args=JSONObject().put("path","output.apk").put("content","test")
                    val name=if(legacy=="*")"write_file" else "filesystem".also {args.put("action","write")}
                    answer("").put("tool_calls",JSONArray().put(JSONObject().put("id","generate")
                        .put("function",JSONObject().put("name",name).put("arguments",args.toString()))))
                }else{
                    val result=messages.getJSONObject(messages.length()-1)
                    assertEquals("generate",result.getString("tool_call_id"))
                    assertTrue(result.getString("content").contains("Demo"))
                    answer("verified")
                }
            }){call->
                val path=call.tool.args.getString("path")
                if(call.tool.legacyId==inspectApkTool){
                    paths+=path
                    ToolReply(ToolResult.success("checked"),fact=ArtifactFact(path,if(path=="output.apk")"Demo" else "Before"))
                }else{
                    events+=WorkEvent("output.apk",FileSignal.Created,null,12)
                    ToolReply(ToolResult.success("written"))
                }
            }
            assertEquals(TaskStage.Completed,end.stage())
            assertEquals(listOf("/input/a.apk","output.apk"),paths)
        }
        assertNull(TurnProgress(prompt,tools,selectedApks=setOf("/other/x.apk")).inputForAudit())
        assertNull(TurnProgress(prompt,tools-inspectApkTool,selectedApks=setOf("/input/a.apk")).inputForAudit())
        assertNull(TurnProgress(prompt+"，不要读取原件",tools,selectedApks=setOf("/input/a.apk")).inputForAudit())
    }

    @Test fun onlyFreshWritesReopenAnAuditAndInvalidateAFormerSuccess()=runBlocking {
        val file="output.apk"
        val versions=mutableMapOf<String,Long>()
        val progress=TurnProgress("应用名应为 Demo。请另存为 output.apk 并核验",
            setOf("read_file",inspectApkTool,pythonTool),events={listOf(WorkEvent(file,FileSignal.Modified,null,10))},
            outputVersions={paths->versions.filterKeys {it in paths}})
        val inspect=tool(inspectApkTool,JSONObject().put("path",file))
        assertNull(progress.outputForAudit())
        versions[file]=1L
        assertEquals(file,progress.outputForAudit())
        progress.observe(inspect,ToolReply(ToolResult.failure("not ready")))
        versions["unrelated.apk"]=2L
        assertNull(progress.outputForAudit())
        assertNotNull(progress.missing())
        versions[file]=3L
        assertEquals(file,progress.outputForAudit())
        progress.observe(inspect,ToolReply(ToolResult.success("verified"),fact=ArtifactFact(file,"Demo")))
        assertNull(progress.missing())
        assertNull(progress.outputForAudit())
        versions[file]=4L
        assertEquals(file,progress.outputForAudit())
        assertNotNull(progress.missing())
        progress.observe(inspect,ToolReply(ToolResult.denied("no")))
        versions[file]=5L
        assertNull(progress.outputForAudit())
    }

    @Test fun checkpointDoesNotStoreArgumentsAndBlocksIdenticalWritesOnResume(){
        val args=JSONObject().put("path","test.txt").put("content","super_secret")
        val op=tool("write_file",args)
        val mark=TurnCheckpoint("scope",0,"id",0,"digest",false).begin(op)
        assertFalse(mark.encode().contains("super_secret"))
        val after=TurnCheckpoint.decode(mark.encode()).settle(ToolReply(ToolResult.success("super_secret")))
        assertEquals(1,after.ok)
        assertEquals("",after.uncertain)
        assertFalse(after.encode().contains("super_secret"))
        val progress=TurnProgress("continue",emptySet(),priorActions=after.effects.toSet())
        assertNotNull(progress.guard(tool("write_file",JSONObject().put("content","super_secret").put("path","test.txt"))))
        assertNull(progress.guard(tool("read_file")))
        assertNull(progress.guard(tool("write_file",args.put("content","next"))))
    }
}
