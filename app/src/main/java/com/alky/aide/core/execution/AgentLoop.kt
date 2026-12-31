package com.alky.aide

import com.alky.aide.engine.TaskStage
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class AgentProtocol { Local, Native, Codex }
internal data class TurnCall(val tool:ResolvedCall,val count:Int,val batch:String?,val familyBatch:Boolean)

/** A direct call may terminate a turn without inventing an assistant message. */
internal sealed interface TurnEnd {
    data class Answer(val message:JSONObject,val status:ToolStatus=ToolStatus.Success):TurnEnd
    data class Direct(val result:ToolResult):TurnEnd

    fun stage(goal:GoalStatus?=null):TaskStage=when {
        this is Answer && status==ToolStatus.Failed->TaskStage.Failed
        this is Answer && status!=ToolStatus.Success->TaskStage.Cancelled
        this is Direct && result.status==ToolStatus.Failed->TaskStage.Failed
        this is Direct && !result.ok->TaskStage.Cancelled
        goal!=null && goal!=GoalStatus.Complete->TaskStage.Interrupted
        else->TaskStage.Completed
    }
}

/** A single-use turn. No Activity, Compose scope, task service or Android storage required. */
internal class AgentLoop(
    private val history:JSONArray,
    private val protocol:AgentProtocol,
    private val projection:ProjectedTools?,
    private val route:Boolean=false,
    private val guidance:TurnGuidance?=null,
    private val compactReads:Boolean=true
) {
    private val resolver=projection?.let(::ToolBatchResolver)
    private val unprojectedIds=hashSetOf<String>()
    private val reads=if(protocol!=AgentProtocol.Local && compactReads)ReadReceipts(protocol==AgentProtocol.Codex) else null

    private fun decode(answer:JSONObject):List<ResolvedCall> {
        if(route && (answer.optJSONArray("tool_calls")?.length() ?: 0)>0)error("条件判断不能调用工具")
        if(resolver!=null)return resolver.resolve(answer).orEmpty()
        // Local shortcuts and the private screen protocol do not use family schemas.
        val args=nativeToolArguments(answer) ?: return emptyList()
        val resolved=args.mapIndexed {i,values->
            val call=answer.getJSONArray("tool_calls").getJSONObject(i)
            val name=call.getJSONObject("function").getString("name")
            if(args.size>1 && name in ToolFamilies.solo)throw InvalidToolBatch("此操作必须单独调用")
            val id=call.getString("id")
            if(id in unprojectedIds)throw InvalidToolBatch("重复调用 ID")
            ResolvedCall(name,values,id,name,"",1)
        }
        unprojectedIds.addAll(resolved.map {it.callId})
        return resolved
    }

    suspend fun run(
        infer:suspend (JSONArray)->JSONObject,
        beforeRequest:suspend (Boolean)->Unit={},
        repair:(InvalidToolBatch)->Unit={},
        onAnswer:(JSONObject,Boolean)->Unit={_,_->},
        continueGoal:()->Boolean={false},
        afterBatch:()->Unit={},
        execute:suspend (TurnCall)->ToolReply
    ):TurnEnd {
        var repairing=false
        while(true){
            yield()
            val changed=guidance?.changed==true
            if(changed){
                reads?.clear()
                guidance.applyTo(history)
                repairing=false
            }
            if(protocol!=AgentProtocol.Local){
                compactToolOutput(history)
                trimToolExchanges(history)
            }
            beforeRequest(changed)
            val answer=if(guidance!=null)guidance.infer(history,infer) ?: continue
                else withContext(Dispatchers.IO){infer(history)}
            currentCoroutineContext().ensureActive()
            val calls=try {
                withContext(Dispatchers.Default){decode(answer)}
            }catch(e:InvalidToolBatch){
                if(guidance?.changed==true)continue
                if(repairing || protocol!=AgentProtocol.Native)throw e
                repairing=true
                repair(e)
                history.put(msg("system","上一批请求格式无效，整批均未执行。"+e.message+
                    "。请按工具规范重新提交该批，使用唯一的调用 ID，不要重复先前已完成的操作。"))
                continue
            }
            if(guidance?.changed==true)continue
            repairing=false
            history.put(answer)
            onAnswer(answer,calls.isNotEmpty())
            if(calls.isEmpty()){
                if(!continueGoal())return TurnEnd.Answer(answer)
                history.put(msg("user","请基于已核验的进度继续推进目标。遇到阻塞请保存原因并停止。"))
                continue
            }
            val families=if(calls.size>1)calls.map {toolFamily(it.legacyId)} else emptyList()
            val nested=families.isNotEmpty() && "" !in families
            val batch=if(nested && families.any {it!=families.first()})UUID.randomUUID().toString() else null
            for(tool in calls){
                currentCoroutineContext().ensureActive()
                val reply=if(guidance?.changed==true) supersededCall()
                    else execute(TurnCall(tool,calls.size,batch,nested && batch==null))
                if(reply.endTurn)return TurnEnd.Direct(reply.result)
                val receipt=reply.message(tool.callId,protocol)
                reads?.record(tool.legacyId,tool.args,receipt,reply.result.ok)
                history.put(receipt)
                // An offline responder has no recovery planner. Never turn a failed
                // read into an ordinary successful response or run a later action.
                if(protocol==AgentProtocol.Local && !reply.result.ok){
                    val last=offlineFailure(reply.result.status==ToolStatus.Denied,reply.payload)
                    history.put(last)
                    onAnswer(last,false)
                    return TurnEnd.Answer(last,reply.result.status)
                }
            }
            afterBatch()
        }
    }
}

internal fun supersededCall()=ToolReply(ToolResult(ToolStatus.Interrupted,"收到用户补充，此操作未执行。请按最新要求重新判断。"))
