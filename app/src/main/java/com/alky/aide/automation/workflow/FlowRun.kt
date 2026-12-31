package com.alky.aide

import com.alky.aide.engine.ExecutionContext
import com.alky.aide.engine.FlowKind
import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskStage
import com.alky.aide.engine.runResumableFlow
import com.alky.aide.engine.FlowPosition

import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

// A job owns a single thread. No request is dispatched from a recomposition.
internal class FlowTurn(val prompt:String,val route:Boolean=false,val shared:List<DeviceChatFile> = emptyList()) {
    var answer:String?=null
    var failure:String?=null
}
internal class FlowDispatch(val thread:String?,private val send:suspend (FlowTurn)->Job){
    suspend fun run(prompt:String,route:Boolean=false,shared:List<DeviceChatFile> = emptyList()):String {
        val turn=FlowTurn(prompt,route,shared)
        val job=send(turn)
        try{job.join()}finally{if(job.isActive)job.cancel()}
        if(job.isCancelled)throw CancellationException("本轮对话已停止")
        return turn.answer ?: error(turn.failure ?: "对话未完成，请查看对话详情")
    }
}

internal class FlowLive(val project:String,val id:String,val thread:String,val timed:Boolean,val interactive:Boolean,val job:Job) {
    val runId=java.util.UUID.randomUUID().toString()
    val owner=ExecutionContext(project,thread,"",runId,id,runId,background=timed)
    val cards=mutableStateMapOf<String,Pair<String,String>>()
    var sent by mutableIntStateOf(0)
    var detail by mutableStateOf(uiString(R.string.work_preparing_chat))
    // One prompt at a time, bound to this exact run. No approval survives cancellation.
    var pending by mutableStateOf<FlowRequest?>(null)
    var priorEffect=false
    var stoppedBeforeFirstApproval=false
        private set
    fun stop(){
        // Read-only preparation is common before the first write. A stopped,
        // unapproved edit has no effect and must not block the next alarm.
        val request=pending
        stoppedBeforeFirstApproval = sent==1 && !priorEffect && request!=null &&
            !request.result.isCompleted && request.name in setOf("write_file","replace_at") &&
            TaskLedger.current(runId)?.changes==0
        job.cancel(CancellationException("已停止工作流"))
    }
}

internal class FlowRequest(val name:String,val args:JSONObject,val details:String,val question:AgentQuestion?=null,val reconnect:Boolean=false,val phoneRoute:PhoneRoute?=null){
    val result=CompletableDeferred<Boolean>()
}

internal object FlowRuns {
    // openProject also runs during a notification hand-off. It must not mark
    // the very tool awaiting review as interrupted while attaching Studio.
    @Volatile var runningProject:String?=null
        private set
    var live by mutableStateOf<FlowLive?>(null)
        private set
    // All entry points and the conversation switch run on Main, including JobService.
    suspend fun execute(shelf:FlowShelf,flow:SavedFlow,timed:Boolean,interactive:Boolean=true,
                        resume:Boolean=false,shared:Boolean=false,confirmed:ConfirmedStep?=null,restart:String?=null,
                        recordConfirmation:(String)->Unit={shelf.append(flow.thread,it)},
                        prepareWorkspace:(suspend ()->Unit)?=null,
                        send:suspend (FlowNode,String)->String) {
        check(live==null){"已有工作流正在运行"}
        FlowDsl.validate(flow.spec)
        val current=shelf.get(flow.id)
        check(current!=null && current.thread==flow.thread && current.spec==flow.spec && current.schedule==flow.schedule) {
            uiString(R.string.resume_changed)
        }
        check(!resume || (!timed && !shared))
        check(confirmed==null || resume)
        // An alarm, a new share, or a stale button must never erase an unfinished run.
        val existing=shelf.store.getString("checkpoint."+flow.id,null)
        check(restart==null || (!timed && !shared && !resume))
        check(resume || existing==restart){uiString(R.string.resume_existing)}
        val run=FlowLive(shelf.project,flow.id,flow.thread,timed,interactive,currentCoroutineContext().job)
        TaskLedger.begin(shelf.app,run.owner,TaskKind.Workflow,flow.spec.name,run.job)
        runningProject=shelf.project
        live=run
        val start=System.currentTimeMillis()
        var excerpt=""
        var state="success"
        var message="已完成"
        var activeJournal:FlowJournal?=null
        try {
            // Claim the run before yielding. Bind the cursor only once the
            // workspace has its final root, before dispatching the first card.
            if(prepareWorkspace!=null) {
                prepareWorkspace()
                check(shelf.get(flow.id)==current && shelf.store.getString("checkpoint."+flow.id,null)==existing) {
                    uiString(R.string.resume_changed)
                }
            }
            val journal=FlowJournal(shelf,flow)
            activeJournal=journal
            var handoff=confirmed
            val position=if(resume)journal.restore(confirmed) else FlowPosition().also {
                if(restart!=null)journal.clear()
            }
            run.sent=position.sent
            if(resume)run.cards.putAll(flow.report?.cards.orEmpty().filterValues {it.first=="success"})
            shelf.report(flow.id,FlowReport(start,"interrupted","上次运行未完成",run.sent,timed,run.cards.toMap()))
            runResumableFlow(flow.spec,{node,prompt->
                TaskLedger.checkpoint(run.owner)
                run.sent++
                run.detail=node.title.ifBlank {if(node.kind==FlowKind.Condition)uiString(R.string.work_checking_condition) else prompt.take(56)}
                if(!timed)TurnService.stage(uiString(R.string.work_workflow_turn_status, run.sent))
                val manual=handoff
                val result=if(manual!=null){
                    check(node.id==manual.bookmark.pending){uiString(R.string.resume_changed)}
                    if(node.kind==FlowKind.Condition)require(manual.result.trim().uppercase() in setOf("YES","NO","是","否")){
                        uiString(R.string.resume_condition)
                    }
                    recordConfirmation(confirmedStepPrefix+manual.result)
                    handoff=null
                    manual.result
                }else send(node,prompt)
                result.also {answer->
                    excerpt=answer.take(160).lineSequence().map {it.trim().trimStart('#',' ','*','-','>')}
                        .firstOrNull {it.isNotBlank()}?.take(80).orEmpty()
                }
            },file=flow.schedule.watch,position=position,save={cursor,pending->
                // An unresolved first step needs manual reconciliation because its
                // temporary share grant must not survive process death.
                journal.record(cursor,pending,shared || handoff?.bookmark?.needsShare==true)
            }) {node,status,detail->
                val description=if(node.kind==FlowKind.Prompt && status=="success" && excerpt.isNotBlank())
                    detail.removeSuffix("已回复")+excerpt else detail
                run.cards[node.id]=status to description.take(180)
                yield()
            }
            journal.clear()
        }catch(timeout:TimeoutCancellationException){
            state="failed";message="本次执行超时，请检查对话回执"
            currentCoroutineContext().ensureActive()
        }catch(cancel:CancellationException){
            state="stopped";message="已停止"
            if(run.stoppedBeforeFirstApproval && !resume)activeJournal?.clear()
            throw cancel
        }catch(error:Exception){
            state="failed";message=error.localizedMessage?.take(200) ?: "执行失败"
        }finally{
            try{
                val cards=run.cards.toMap().mapValues {(_,value)->
                    if(value.first=="running")state to message else value
                }
                shelf.report(flow.id,FlowReport(start,state,message,run.sent,timed,cards))
            }finally{
                TaskLedger.move(run.runId,when(state){"success"->TaskStage.Completed;"stopped"->TaskStage.Cancelled;else->TaskStage.Failed})
                live=null;runningProject=null
            }
        }
    }
}

// Designing a workflow never grants the generator tools or starts the proposed steps.
internal class FlowModel(private val context:Context,private val session:ModelSession) {
    private val prefs=context.getSharedPreferences("studio",0)
    val address=prefs.getString("url","").orEmpty()
    private val configured=prefs.getString("model","").orEmpty()
    val model=prefs.getString("chatModel",if(address.isBlank()||configured.isBlank())offlineModel else configured).orEmpty()
    val backend=if(prefs.getString("modelEngine",null)==ModelEngine.Codex.name) ModelEngine.Codex else ModelEngine.Native
    private val effort=prefs.getString(effortKey(address,model),"")?.takeIf {it.isNotBlank()}

    suspend fun generate(request:String):String {
        require(model!=offlineModel && address.isNotBlank()){"请在对话里选择在线模型后再生成"}
        val input=JSONArray().put(msg("system",FlowDsl.generation("")))
            .put(msg("user",request))
        val engine=open(null,null,key())
        val result=try {withContext(Dispatchers.IO){engine.next(input,emptySet()){} }}
            finally {engine.finishExchange()}
        check((result.optJSONArray("tool_calls")?.length() ?: 0)==0){"生成工作流时不能调用工具"}
        check(!result.isNull("content") && result.optString("content").isNotBlank()){"模型未返回工作流"}
        return result.getString("content")
    }

    val offline get()=model==offlineModel
    val codex get()=!offline && backend==ModelEngine.Codex
    suspend fun key()=withContext(Dispatchers.IO){session.key(context,address)}
    fun scope(key:String)=listOf(address,model,chatDigest(key))
    fun recorder(shelf:FlowShelf,id:String)=if(!offline && LastRequests.enabled(context))
        RequestRecorder(context,requestSlot(shelf.project,id),backend) else null

    fun open(capture:RequestRecorder?,meter:TurnMeter?,credential:String,
        previous:String="",project:String?=null,route:Boolean=false,summary:TurnSummary?=null,plan:(List<String>)->Unit={}):TurnEngine =
        openTurnEngine(context,backend,address,model,credential,capture,meter,effort,summary){
            CodexSession(previous,project!=null,projectKey=project,onPlan=plan,interactions=!route)
        }
}

internal suspend fun runTimedFlow(context:Context,project:String,id:String,schedule:FlowSchedule):Boolean =
    withContext(Dispatchers.Main.immediate){
        val shelf=FlowShelf(context,project)
        val flow=shelf.get(id) ?: return@withContext true
        if(!schedule.scheduled || flow.schedule!=schedule)return@withContext true
        // A new alarm cannot silently start over after an interrupted run.
        if(shelf.store.contains("checkpoint.$id"))return@withContext true
        val host=FlowChatGate.host
        if(FlowRuns.live!=null || host?.occupied?.invoke()==true)return@withContext false
        val session=host?.takeIf {it.project==project && it.visible(flow.thread)}?.session ?: ModelSession()
        val model=FlowModel(context.applicationContext,session)
        supervisorScope {
            val worker=async {
                val task=currentCoroutineContext().job
                val app=context.applicationContext
                val background=FlowBackground(app,shelf,flow.thread,model)
                try {
                    FlowRuns.execute(shelf,flow,true,interactive=false,prepareWorkspace=background::prepareWorkspace){node,prompt->
                        val run=checkNotNull(FlowRuns.live)
                        val route=node.kind==FlowKind.Condition
                        TaskAlerts.schedule(app,project,flow.thread,task,uiString(R.string.work_workflow_turn_status, run.sent))
                        background.reply(run,prompt,route)
                    }
                }finally{TaskAlerts.schedule(app,project,flow.thread,task,null)}
            }
            try {worker.await()}catch(e:CancellationException){currentCoroutineContext().ensureActive()}
        }
        val state=shelf.get(id)?.report?.state
        if(state=="success" || state=="failed")TaskAlerts.workflow(context,project,flow.thread,state=="failed")
        true
    }

internal object FlowChatGate {
    class Host(val project:String,val occupied:()->Boolean,val visible:(String)->Boolean,
        val session:ModelSession,val dirty:()->Boolean,val sandbox:SandboxSession,
        val phone:(SkyRequest)->Unit,val install:(java.io.File)->Unit)
    var host:Host?=null
}
