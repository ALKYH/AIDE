package com.alky.aide

import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

// A job owns a single thread. No request is dispatched from a recomposition.
internal class FlowTurn(val prompt:String,val route:Boolean=false) {
    var answer:String?=null
    var failure:String?=null
}
internal class FlowDispatch(val thread:String?,private val send:(FlowTurn)->Job){
    suspend fun run(prompt:String,route:Boolean=false):String {
        val turn=FlowTurn(prompt,route)
        val job=send(turn)
        try{job.join()}finally{if(job.isActive)job.cancel()}
        if(job.isCancelled)throw CancellationException("本轮对话已停止")
        return turn.answer ?: error(turn.failure ?: "对话未完成，请查看对话详情")
    }
}

internal class FlowLive(val project:String,val id:String,val timed:Boolean,val interactive:Boolean,val job:Job) {
    val cards=mutableStateMapOf<String,Pair<String,String>>()
    var sent by mutableIntStateOf(0)
    var detail by mutableStateOf("正在准备对话")
    // One prompt at a time, bound to this exact run. No approval survives cancellation.
    var pending by mutableStateOf<FlowRequest?>(null)
    fun stop(){job.cancel(CancellationException("已停止工作流"))}
}

internal class FlowRequest(val name:String,val args:JSONObject,val details:String,val question:AgentQuestion?=null,val reconnect:Boolean=false){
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
    suspend fun execute(shelf:FlowShelf,flow:SavedFlow,timed:Boolean,interactive:Boolean=true,send:suspend (FlowNode,String)->String) {
        check(live==null){"已有工作流正在运行"}
        FlowDsl.validate(flow.spec)
        val run=FlowLive(shelf.project,flow.id,timed,interactive,currentCoroutineContext().job)
        runningProject=shelf.project
        live=run
        val start=System.currentTimeMillis()
        var excerpt=""
        var state="success"
        var message="已完成"
        try {
            shelf.report(flow.id,FlowReport(start,"interrupted","上次运行未完成",0,timed,emptyMap()))
            runFlow(flow.spec,{node,prompt->
                currentCoroutineContext().ensureActive()
                run.sent++
                run.detail=node.title.ifBlank {if(node.kind==FlowKind.Condition)"判断分支" else prompt.take(56)}
                if(!timed)TurnService.stage("工作流 · 第 "+run.sent+" 轮")
                send(node,prompt).also {answer->
                    excerpt=answer.take(160).lineSequence().map {it.trim().trimStart('#',' ','*','-','>')}
                        .firstOrNull {it.isNotBlank()}?.take(80).orEmpty()
                }
            }) {node,status,detail->
                val description=if(node.kind==FlowKind.Prompt && status=="success" && excerpt.isNotBlank())
                    detail.removeSuffix("已回复")+excerpt else detail
                run.cards[node.id]=status to description.take(180)
                yield()
            }
        }catch(timeout:TimeoutCancellationException){
            state="failed";message="本次执行超时，请检查对话回执"
            currentCoroutineContext().ensureActive()
        }catch(cancel:CancellationException){
            state="stopped";message="已停止"
            throw cancel
        }catch(error:Exception){
            state="failed";message=error.localizedMessage?.take(200) ?: "执行失败"
        }finally{
            try{
                val cards=run.cards.toMap().mapValues {(_,value)->
                    if(value.first=="running")state to message else value
                }
                shelf.report(flow.id,FlowReport(start,state,message,run.sent,timed,cards))
            }finally{live=null;runningProject=null}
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
        when(backend){
            ModelEngine.Native -> Agent(address,model,credential).also {agent->
                agent.reasoningEffort=effort
                agent.summary=summary
                agent.recorder=capture
                agent.reportUsage=meter?.let {it::record}
            }
            ModelEngine.Codex -> CodexAgent(context,address,model,credential).also {agent->
                agent.recorder=capture
                agent.configure(CodexSession(previous,project!=null,effort=effort,projectKey=project,
                    onPlan=plan,onUsage={meter?.record(it)},interactions=!route,summary=summary))
            }
        }
}

internal suspend fun runTimedFlow(context:Context,project:String,id:String,schedule:FlowSchedule):Boolean =
    withContext(Dispatchers.Main.immediate){
        val shelf=FlowShelf(context,project)
        val flow=shelf.get(id) ?: return@withContext true
        if(schedule.kind=="off" || flow.schedule!=schedule)return@withContext true
        val host=FlowChatGate.host
        if(FlowRuns.live!=null || host?.occupied?.invoke()==true)return@withContext false
        val session=host?.takeIf {it.project==project && it.visible(id)}?.session ?: ModelSession()
        val model=FlowModel(context.applicationContext,session)
        supervisorScope {
            val worker=async {
                val task=currentCoroutineContext().job
                val app=context.applicationContext
                val background=FlowBackground(app,shelf,id,model)
                try {
                    FlowRuns.execute(shelf,flow,true,interactive=false){node,prompt->
                        val run=checkNotNull(FlowRuns.live)
                        val route=node.kind==FlowKind.Condition
                        TaskAlerts.schedule(app,project,id,task,"工作流 · 第 "+run.sent+" 轮")
                        background.reply(run,prompt,route)
                    }
                }finally{TaskAlerts.schedule(app,project,id,task,null)}
            }
            try {worker.await()}catch(e:CancellationException){currentCoroutineContext().ensureActive()}
        }
        val state=shelf.get(id)?.report?.state
        if(state=="success" || state=="failed")TaskAlerts.workflow(context,project,id,state=="failed")
        true
    }

internal object FlowChatGate {
    class Host(val project:String,val occupied:()->Boolean,val visible:(String)->Boolean,
        val session:ModelSession,val dirty:()->Boolean,val sandbox:SandboxSession,
        val phone:(SkyRequest)->Unit,val install:(java.io.File)->Unit)
    var host:Host?=null
}
