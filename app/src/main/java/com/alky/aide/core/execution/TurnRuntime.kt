package com.alky.aide

import android.content.Context
import com.alky.aide.engine.ExecutionContext
import com.alky.aide.engine.TaskKind
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal fun openTurnEngine(
    app:Context,backend:ModelEngine,endpoint:String,model:String,key:String,
    recorder:RequestRecorder?,meter:TurnMeter?,effort:String?,summary:TurnSummary?,
    pulses:TokenPulse?=null,session:()->CodexSession
):TurnEngine=when(backend){
    ModelEngine.Native->Agent(endpoint,model,key).also {
        it.recorder=recorder
        it.reasoningEffort=effort
        it.summary=summary
        it.pulses=pulses
        it.reportUsage=meter?.let {value->value::record}
    }
    ModelEngine.Codex->{
        // Finish preparing the session before allocating sockets.
        val config=session()
        CodexAgent(app,endpoint,model,key).also {client->
            try {
                client.recorder=recorder
                client.configure(config.copy(effort=effort,summary=summary,pulses=pulses,
                    onUsage={value->config.onUsage(value);meter?.record(value)}))
            }catch(error:Exception){
                client.close()
                throw error
            }
        }
    }
}

/** The host supplies UI/scheduler interactions. The runtime owns the model and tool exchange. */
internal class TurnRuntime(
    private val app:Context,
    private val owner:ExecutionContext,
    private val timeline:ChatTimeline,
    private val agent:TurnEngine?,
    private val tools:Set<String>,
    private val projection:ProjectedTools?,
    private val summary:TurnSummary?,
    private val route:Boolean,
    private val privateScreen:Boolean=false,
    private val journal:TurnJournal?=null
) {
    private val protocol=when(agent){
        null->AgentProtocol.Local
        is CodexAgent->AgentProtocol.Codex
        else->AgentProtocol.Native
    }

    suspend fun run(
        history:JSONArray,
        guidance:TurnGuidance?=null,
        progress:TurnProgress?=null,
        continueVerification:Boolean=true,
        windowChars:Int=128_000,
        beforeRequest:suspend (Boolean)->Unit={},
        textSink:()->(String)->Unit={{}},
        onAnswer:(JSONObject,Boolean)->Unit={_,_->},
        repair:(InvalidToolBatch)->Unit={},
        continueGoal:()->Boolean={false},
        afterBatch:()->Unit={},
        local:suspend ()->JSONObject,
        execute:suspend (TurnCall)->ToolReply
    ):TurnEnd {
        if(journal!=null && agent is CodexAgent)agent.onTurnOpened(journal::opened)
        val loop=AgentLoop(history,protocol,if(agent==null)null else projection,route,guidance,!privateScreen,
            if(agent==null || route || privateScreen)null else progress,windowChars,continueVerification)
        return loop.run(
            infer={messages->
                if(agent==null)local()
                else {
                    // A cancelled HTTP reader can outlive its awaiter. Pin the
                    // renderer to this request and ignore late SSE callbacks.
                    journal?.request()
                    currentCoroutineContext().ensureActive()
                    val request=currentCoroutineContext().job
                    val render=textSink()
                    agent.runModel(app,owner,messages,projection ?: tools){text->
                        if(request.isActive){
                            if(summary?.waiting?.value==true && text.isNotBlank())summary.flush()
                            render(text)
                        }
                    }
                }
            },
            beforeRequest={changed->
                beforeRequest(changed)
                summary?.nextRequest()
                TaskLedger.checkpoint(owner)
            },
            onAnswer={answer,hasCalls->
                val progress=summary!=null && hasCalls && !answer.isNull("content") && answer.optString("content").isNotBlank()
                if(progress)summary.append("progress",0,answer.getString("content"),complete=true)
                summary?.flush()
                onAnswer(answer,progress)
            },
            repair=repair,continueGoal=continueGoal,afterBatch=afterBatch,execute=execute
        )
    }

    /** Start and settle the card exactly once, even if the host is cancelled during review. */
    suspend fun invoke(call:TurnCall,block:suspend (ExecutionContext)->ToolReply):ToolReply {
        val tool=call.tool
        val redact=privateScreen || tool.legacyId in knowledgeTools || tool.legacyId in pythonActions
        val id=timeline.startCall(tool.legacyId,if(redact)JSONObject() else tool.args,owner.turnId,call.batch,call.familyBatch)
        val child=owner.child(id)
        val reply=try {
            TaskLedger.begin(app,child,TaskKind.Tool,tool.legacyId,currentCoroutineContext().job,owner.turnId)
            journal?.begin(tool)
            currentCoroutineContext().ensureActive()
            block(child).also {journal?.settle(it)}
        }catch(e:Exception){
            val stopped=e is CancellationException || e is ToolDenied
            timeline.finishCall(id,if(stopped)"stopped" else "failed",
                if(e is CancellationException)"已停止" else e.localizedMessage ?: "工具调用失败")
            throw e
        }
        if(!reply.deferred){
            val tail=if(tool.legacyId=="read_file" && reply.result.ok)reply.result.text else ""
            timeline.finishCall(id,reply.result.status.cardState,reply.detail,tail,reply.schemeId,reply.flowId)
        }
        return reply
    }

    suspend fun dispatch(child:ExecutionContext,name:String,interaction:Boolean,
                         body:suspend ()->String):ToolResult {
        return try {
            ToolResult.success(ToolRegistry.dispatch(app,child,name,if(interaction)tools+name else tools,body))
        }catch(e:Exception){
            currentCoroutineContext().ensureActive()
            ToolResult.exception(e)
        }
    }
}

internal fun ToolResult.withPhone(receipt:PhoneReceipt?):ToolResult =
    if(ok && receipt!=null && receipt.state!="ok")ToolResult(ToolStatus.Failed,receipt.detail) else this

internal fun ToolResult.replyFor(name:String,detail:String=text)=ToolReply(this,
    payload=if(name==phoneTool)phoneToolPayload(text,ok) else text,detail=detail)
