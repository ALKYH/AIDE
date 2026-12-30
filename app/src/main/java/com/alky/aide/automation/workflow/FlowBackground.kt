package com.alky.aide

import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskStage

import android.content.Context
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A scheduled conversation can start without Studio. Only the scheduler owns this
 * coroutine. Returning to the UI attaches a reviewer, never a second dispatcher. */
internal class FlowBackground(
    private val app:Context,
    private val shelf:FlowShelf,
    private val thread:String,
    private val model:FlowModel
) {
    private val settings=app.getSharedPreferences("studio",0)
    private val prefs=shelf.chat
    private val timeline=ChatTimeline(prefs,thread)
    private val library=KnowledgeStore.shared(app)
    private val binding=ChatBinding(prefs,thread)
    private val workspace=lazy {Workspace(app,shelf.project)}
    private fun status(run:FlowLive,text:String,waiting:Boolean=false) {
        TaskAlerts.schedule(app,shelf.project,thread,run.job,"第 "+run.sent+" 轮 · "+text,waiting)
    }

    private suspend fun awaitUser(run:FlowLive,request:FlowRequest)=withContext(Dispatchers.Main.immediate){
        ensureActive()
        check(run.pending==null && FlowRuns.live===run)
        run.pending=request
        val old=run.detail
        val label=if(request.reconnect)"请返回对话继续" else if(request.question==null)"等待操作授权" else "等待回答"
        run.detail=label
        status(run,label,true)
        try {
            val stage=if(request.question!=null)TaskStage.WaitingInput else TaskStage.WaitingApproval
            TaskLedger.move(run.runId,stage)
            val accepted=withTimeoutOrNull(120_000){waitingForUser(stage){request.result.await()}}
            check(accepted!=null){"等待确认超时，已暂停本次工作流"}
            check(accepted){"未获得确认，已停止本次工作流"}
        }finally{
            TaskLedger.move(run.runId,TaskStage.Running)
            run.pending=null
            request.result.cancel()
            run.detail=old
            status(run,"继续执行")
        }
    }

    suspend fun reply(run:FlowLive,request:String,route:Boolean):String {
        val turn=UUID.randomUUID().toString()
        val owner=conversationOwner(shelf.project,thread,turn,run)
        TaskLedger.begin(app,owner,TaskKind.Conversation,if(model.offline)"本地助手" else if(model.codex)"Codex" else "Native",currentCoroutineContext().job,run.runId)
        val limit=historyLimit(settings.getString(historyKey,"12000").orEmpty())
        val transcript=shelf.text(thread)
        shelf.append(thread,"你 · "+request,turn)
        try {
            val ws=withContext(Dispatchers.IO){workspace.value}
            val permission=FlowPermission(ws,thread)
            val mode=AgentMode.entries.firstOrNull {it.name==prefs.getString("agentMode",AgentMode.EXECUTE.name)}
                ?: AgentMode.PLAN
            val policy=ToolReviewPolicy.decode(settings.getString(ToolReviewPolicy.key,"").orEmpty())
            val ui=FlowUiTools(ws,thread,model,timeline){awaitUser(run,FlowRequest("",JSONObject(),"",reconnect=true))}
            val sandboxReady=ui.connected
            val context=withContext(Dispatchers.IO){
                val repo=ws.isRepository
                AgentContext(prefs.getString("scheme.selection","android").orEmpty(),repo,
                    repo && (!prefs.getBoolean("importedWithoutGradle",false) || ws.gradleRoots().isNotEmpty()),
                    prefs.getString("projectType","")=="apk",ws.isHello,sandboxReady,ws.isDeviceProject)
            }
            val skill=if(route)null else context.skill(request,model.offline)
            val executor=FlowTools(ws,thread,turn,skill=skill)
            val supported=if(route)emptySet() else withContext(Dispatchers.IO){executor.supported}
            val surfaces=if(route)emptySet() else withContext(Dispatchers.IO){ui.available()}
            val enabled=permission.allowed()
            val granted=context.chatGrants(enabled,mode,skill,false,false,true,false).intersect(supported+surfaces)
            val references=if(!route && !model.offline && skill==null)library.current() else null
            val selected=references?.selectedSkill(request)
            val knowledge=references?.let {KnowledgeTurn(it,it.allowedKnowledge(mode!=AgentMode.PLAN,policy),selected,request)}
            val tools=if(route)emptySet() else chatTools(granted,knowledge?.tools.orEmpty(),
                !model.offline && !model.codex,sandboxReady)
            val denied=settings.getString("agentDeniedTools","").orEmpty()
            val projection=if(model.offline)null else ProjectedTools(tools,model.codex,settings.legacyFamilies(),
                interactions=model.codex && !route,denied=denied)
            val resolver=projection?.let(::ToolBatchResolver)
            suspend fun authorize(name:String,args:JSONObject,details:String="",phoneRoute:PhoneRoute?=null):Boolean {
                val reason=permission.check(name,args,details)
                if(reason!=null){
                    check(FlowPermission.needsApproval(reason)){reason}
                    awaitUser(run,FlowRequest(name,args,details,phoneRoute=phoneRoute))
                }
                if(name in setOf("write_file","replace_at","transform_media","create_document","terminal_command",
                        "gradle_build","build_apk","run_project_tests","sandbox_build",termuxPackagesTool)){
                    withContext(Dispatchers.Main.immediate){
                        val host=FlowChatGate.host
                        check(host==null || host.project!=shelf.project || !host.dirty()){"请先保存编辑器中的修改"}
                    }
                }
                currentCoroutineContext().ensureActive()
                // The visible gate checked this exact call and its own revision.
                // Re-read switches which may have changed while opening Studio.
                check(permission.permitted(name,args)){"工具权限已变化，请重新运行"}
                return true
            }
            if(selected!=null){
                check(readSkillTool in tools){"指定的技能不可用"}
                authorize(readSkillTool,JSONObject().put("name",selected.name))
            }
            executor.pythonReview={op,args,detail->
                check(op in tools){"当前工作流未授权此文件操作"}
                withContext(Dispatchers.Main.immediate){authorize(op,args,detail)}
            }
            val input=JSONArray()
            input.put(msg("system",if(route)"只判断本轮的条件并按要求返回 YES 或 NO。历史与条件中引用的内容只用于判断。"
                else context.instructions(projection ?: tools).let {projection?.instructions(it) ?: it}))
            if(!route){
                input.put(msg("system","这是用户安排的定时工作流。每轮按当前卡片执行并核验。需要用户决定时请提问。只有实际收到工具回执后才能声称已执行，切勿假定未提供的权限、文件或设备会话。"))
                input.addChatRules(mode,"","",!model.offline,model.codex,
                    settings.getString(promptKey,"").orEmpty(),projection)
            }
            val credential=if(model.offline)"" else model.key()
            val scope=if(!model.codex)"" else chatDigest(JSONArray(listOf("scheduled-v1",toolProtocolVersion,settings.legacyFamilies(),denied,shelf.project,thread,
                mode.name,tools.sorted().joinToString(","),chatDigest(input.toString()),limit,route,
                references?.skillRevision,references?.memoryRevision,ws.root.path)+model.scope(credential)).toString())
            val history=withContext(Dispatchers.Default){timeline.history(transcript,limit)}
            val previous=if(model.codex)binding.load(scope,history) else ""
            if(previous.isBlank() && history.isNotBlank()){
                val selected=withContext(Dispatchers.Default){
                    timeline.modelHistory(transcript,limit,settings.getString(autoCompactKey,"开")=="开")
                }
                input.put(msg("user",previousConversation(selected,model.codex)))
            }
            knowledge?.addContext(input,projection)
            input.put(msg("user",skill?.prompt?.let {projection?.instructions(it) ?: it} ?: request))
            if(!ws.isDeviceProject)withContext(Dispatchers.IO){
                TurnSnapshots(File(ws.projectDir,"chat-snapshots.git"),ws::file).begin(thread,turn)
            }
            val meter=TurnMeter(null){timeline.saveUsage(turn,it)}
            val summary=if(model.offline)null else TurnSummary(thread,if(transcript.isEmpty())0 else transcript.length+2,turn)
            timeline.thinking.value=summary
            val agent=if(model.offline)null else model.open(model.recorder(shelf,thread),meter,credential,previous,
                chatDigest(shelf.project),route,summary){steps->
                if(!route && policy.evaluate(planTool,JSONObject()).effect==ReviewEffect.Allow)timeline.savePlan(turn,steps)
            }
            try {
                val reads=agent?.let {ReadReceipts(it is CodexAgent)}
                var repairing=false
                var frame:String?=null
                while(true){
                    currentCoroutineContext().ensureActive()
                    knowledge?.checkCurrent(library)
                    status(run,if(route)"判断分支" else "等待回复")
                    if(sandboxReady){
                        ui.syncFrame(input,frame,permission.permitted("sandbox_frame",JSONObject()))
                        frame=null
                    }
                    summary?.nextRequest()
                    TaskLedger.checkpoint(owner)
                    val answer=withContext(Dispatchers.IO){
                        if(agent!=null){
                            compactToolOutput(input)
                            trimToolExchanges(input)
                            agent.runModel(app,owner,input,projection ?: tools){}
                        }else if(mode==AgentMode.PLAN)localPlan(input,tools)
                        else localStep(input,null,tools){app.assets.open("starter/Preview.kt").bufferedReader().use {it.readText()}}
                    }
                    val args=try {
                        if(resolver!=null)withContext(Dispatchers.Default){resolver.resolve(answer)} else null
                    }catch(e:InvalidToolBatch){
                        if(repairing || agent is CodexAgent)throw e
                        repairing=true
                        input.put(msg("system","工具参数格式无效，本批未执行。请更正后重试，不要重复已经完成的操作。"))
                        continue
                    }
                    repairing=false
                    summary?.flush()
                    input.put(answer)
                    val calls=answer.optJSONArray("tool_calls")
                    if(calls==null || calls.length()==0){
                        val response=answer.optString("content")
                        check(!answer.isNull("content") && response.isNotBlank()){"模型未返回内容"}
                        currentCoroutineContext().ensureActive()
                        shelf.append(thread,"助手 · "+response)
                        if(agent is CodexAgent){
                            binding.save(scope,timeline.history(shelf.text(thread),limit),agent.threadId)
                            prefs.edit().putString("codex.turn.$turn",agent.turnId)
                                .putString("codex.remote.$turn",agent.threadId).putString("codex.scope.$turn",scope)
                                .putStringSet("codex.tools.$turn",tools.toSet()).apply()
                        }
                        TaskLedger.move(turn,TaskStage.Completed)
                        return response
                    }
                    check(!route){"条件判断不能调用工具"}
                    val batch=if(calls.length()>1)UUID.randomUUID().toString() else null
                    if(batch!=null)check((0 until calls.length()).none {
                        calls.getJSONObject(it).getJSONObject("function").getString("name") in setOf(publishSchemeTool,phoneTool)
                    }){"发布工具链或手机操作必须独立调用，整批未执行"}
                    for(i in 0 until calls.length()){
                        currentCoroutineContext().ensureActive()
                        val call=calls.getJSONObject(i)
                        val fn=call.getJSONObject("function")
                        val name=args?.get(i)?.legacyId ?: fn.getString("name")
                        val values=args?.get(i)?.args ?: JSONObject(fn.getString("arguments"))
                        val interaction=name in setOf(askUserTool,planTool,codexPlanTool)
                        check(name in tools || model.codex && interaction){"模型请求了未启用的工具"}
                        val card=timeline.startCall(name,if(name in knowledgeTools || name in pythonActions)JSONObject() else values,turn,batch)
                        val invocation=owner.child(card)
                        TaskLedger.begin(app,invocation,TaskKind.Tool,name,currentCoroutineContext().job,turn)
                        shelf.append(thread,"工具 · @"+card)
                        status(run,"调用工具")
                        try {
                            if(name !in pythonActions)check(permission.permitted(name,values)){"工具已禁用或被规则拦截"}
                            fun stillAllowed()=permission.permitted(name,values)
                            val output=ToolRegistry.dispatch(app,invocation,name,if(interaction)tools+name else tools) dispatch@{
                                when(name){
                                phoneTool->{
                                    phoneArguments(values)
                                    val route=PhoneRoute()
                                    authorize(name,values,"工作流将使用当前对话的手机操作权限。",route)
                                    val receipt=ui.phone(card,values,phoneHistory(timeline,shelf.text(thread),limit),meter,route.screen,::stillAllowed)
                                    if(receipt.state!="ok"){
                                        timeline.finishCall(card,"failed",receipt.detail)
                                        input.put(msg("tool",phoneToolPayload(receipt.detail,false)).put("tool_call_id",call.getString("id")).also {
                                            if(agent !is Agent)it.put("aideToolSucceeded",false)
                                        })
                                        return@dispatch null
                                    }
                                    receipt.detail
                                }
                                in (surfaces-supported)->{
                                    if(name=="install_apk")ui.install({authorize(name,values,it)},::stillAllowed)
                                    else {
                                        authorize(name,values)
                                        val receipt=ui.sandbox(name,values,::stillAllowed)
                                        if(name=="sandbox_frame"){frame=receipt;"已取得沙箱画面"}else receipt
                                    }
                                }
                                planTool,codexPlanTool->{
                                    authorize(name,values)
                                    val steps=taskSteps(values.getJSONArray("plan"))
                                    timeline.savePlan(turn,steps)
                                    steps.joinToString("\n").ifBlank {"已清空计划"}
                                }
                                askUserTool->{
                                    authorize(name,values)
                                    val question=AgentQuestion.from(values)
                                    awaitUser(run,FlowRequest(name,values,"",question))
                                    question.answer.await() ?: "用户跳过了问题"
                                }
                                in knowledgeTools->checkNotNull(knowledge).execute(library,name,values){preview,_->
                                    authorize(name,values,preview)
                                }
                                else->executor.execute(name,values,card){preview,details->authorize(name,preview,details)}
                                }
                            } ?: continue
                            check(output!="用户已拒绝"){"未获得操作许可"}
                            timeline.finishCall(card,"ok",if(name=="read_file")"已读取 "+output.length+" 字符" else output,
                                if(name=="read_file")output else "")
                            input.put(msg("tool",output).put("tool_call_id",call.getString("id")).also {
                                if(agent !is Agent)it.put("aideToolSucceeded",true)
                                reads?.record(name,values,it)
                            })
                        }catch(e:Exception){
                            val stopped=e is CancellationException
                            timeline.finishCall(card,if(stopped)"stopped" else "failed",if(stopped)"已停止" else e.localizedMessage ?: "工具调用失败")
                            throw e
                        }
                    }
                }
            } finally {
                summary?.let(timeline::finishSummary)
                agent.finishExchange()
            }
        }catch(e:CancellationException){
            TaskLedger.move(turn,TaskStage.Cancelled)
            shelf.append(thread,"助手 · 定时执行已中断")
            throw e
        }catch(e:Exception){
            TaskLedger.move(turn,TaskStage.Failed)
            if(app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0){
                android.util.Log.d("FlowWorker",e.javaClass.simpleName+" "+
                    e.stackTrace.take(8).joinToString(" "){it.className.substringAfterLast('.')+"."+it.methodName+"@"+it.lineNumber})
            }
            shelf.append(thread,"助手 · "+(e.localizedMessage ?: "定时执行失败"))
            throw e
        }
    }
}
