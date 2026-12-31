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
    // A scheduled invocation can be the project's first open. The workspace
    // allocates the root and may seed the project type, both part of its scope.
    suspend fun prepareWorkspace() {
        withContext(Dispatchers.IO) { workspace.value }
    }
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
            requireApproval(accepted,"未获得确认，已停止本次工作流")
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
                val runtime=TurnRuntime(app,owner,timeline,agent,tools,projection,summary,route)
                var frame:String?=null
                val progress=if(route || model.offline || mode==AgentMode.PLAN)null else
                    TurnProgress(request,tools,events={TaskLedger.files(app,turn)},currentPlan={timeline.readPlan(turn)},
                        outputVersions={TaskLedger.outputVersions(app,turn,it)})
                val window=settings.getString(windowKey(model.address,model.model),"")?.toLongOrNull()
                val end=runtime.run(input,progress=progress,windowChars=exchangeBudget(window),beforeRequest={
                    knowledge?.checkCurrent(library)
                    status(run,if(route)"判断分支" else "等待回复")
                    if(sandboxReady){
                        ui.syncFrame(input,frame,permission.permitted("sandbox_frame",JSONObject()))
                        frame=null
                    }
                },local={
                    if(mode==AgentMode.PLAN)localPlan(input,tools)
                    else localStep(input,null,tools){app.assets.open("starter/Preview.kt").bufferedReader().use {it.readText()}}
                }){call->
                    val name=call.tool.legacyId
                    val values=call.tool.args
                    val interaction=name in setOf(askUserTool,planTool,codexPlanTool)
                    check(name in tools || model.codex && interaction){"模型请求了未启用的工具"}
                    runtime.invoke(call){invocation->
                        val card=invocation.taskId
                        shelf.append(thread,"工具 · @"+card)
                        status(run,"调用工具")
                        fun stillAllowed()=permission.permitted(name,values)
                        if(name !in pythonActions)requireApproval(stillAllowed(),"工具已禁用或被规则拦截")
                        var reviewed=false
                        suspend fun review(args:JSONObject,details:String="",screen:PhoneRoute?=null):Boolean {
                            reviewed=false
                            authorize(name,args,details,screen)
                            reviewed=true
                            return true
                        }
                        var phone:PhoneReceipt?=null
                        val raw=runtime.dispatch(invocation,name,interaction){
                            when(name){
                                phoneTool->{
                                    phoneArguments(values)
                                    val route=PhoneRoute()
                                    review(values,"工作流将使用当前对话的手机操作权限。",route)
                                    val receipt=ui.phone(card,values,phoneHistory(timeline,shelf.text(thread),limit),meter,route.screen,::stillAllowed)
                                    phone=receipt
                                    receipt.detail
                                }
                                in (surfaces-supported)->{
                                    if(name=="install_apk")ui.install({review(values,it)},::stillAllowed)
                                    else {
                                        review(values)
                                        val receipt=ui.sandbox(name,values,::stillAllowed)
                                        if(name=="sandbox_frame"){frame=receipt;"已取得沙箱画面"}else receipt
                                    }
                                }
                                planTool,codexPlanTool->{
                                    review(values)
                                    val steps=taskSteps(values.getJSONArray("plan"))
                                    timeline.savePlan(turn,steps)
                                    steps.joinToString("\n").ifBlank {"已清空计划"}
                                }
                                askUserTool->{
                                    review(values)
                                    val question=AgentQuestion.from(values)
                                    awaitUser(run,FlowRequest(name,values,"",question))
                                    question.answer.await() ?: "用户跳过了问题"
                                }
                                in knowledgeTools->checkNotNull(knowledge).execute(library,name,values){preview,_->
                                    review(values,preview)
                                }
                                else->executor.execute(name,values,card){preview,details->review(preview,details)}
                            }
                        }
                        val result=raw.withPhone(phone)
                        // A scheduled run cannot ask the model to retry an uncertain write,
                        // an expired approval or a change of scope. A reviewed read may recover.
                        if(!result.ok && phone==null){
                            if(result.status==ToolStatus.Denied)throw ToolDenied(result.text)
                            check(agent!=null && reviewed && isReadTool(name) && stillAllowed()){result.text}
                        }
                        if(name.mayChangeState())run.priorEffect=true
                        result.replyFor(name,if(name=="read_file" && result.ok)"已读取 "+result.text.length+" 字符" else result.text).copy(fact=executor.takeFact())
                    }
                }
                if(end is TurnEnd.Incomplete)error(end.reason)
                check(end is TurnEnd.Answer){"工作流未返回最终答复"}
                check(end.stage()==TaskStage.Completed){end.message.optString("content","工作流未完成")}
                val answer=end.message
                val response=answer.optString("content")
                check(!answer.isNull("content") && response.isNotBlank()){"模型未返回内容"}
                currentCoroutineContext().ensureActive()
                shelf.append(thread,"助手 · "+response)
                if(agent is CodexAgent){
                    binding.saveTurn(scope,timeline.history(shelf.text(thread),limit),agent,turn,tools)
                }
                TaskLedger.move(turn,end.stage())
                return response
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
