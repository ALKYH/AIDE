package com.alky.aide

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Maintenance does not create a user turn, overwrite a draft, or add a tool to the model. */
internal class ChatMaintenance(
    private val app:Context,private val timeline:ChatTimeline,private val project:String,
    private val endpoint:String,private val model:String,private val credential:String
){
    suspend fun mutate(mutation:GoalMutation){
        val agent=CodexAgent(app,endpoint,model,credential)
        try {
            agent.configure(CodexSession(projectKey=chatDigest(project),mutation=mutation))
            agent.next(JSONArray(),emptySet(),null)
        }finally {agent.finishExchange()}
    }

    suspend fun compact(transcript:String,limit:Int,engine:ModelEngine,scope:String,onUsage:(ContextUsage)->Unit):String {
        val thread=timeline.thread
        val online=model!=offlineModel
        fun recorder()=if(LastRequests.enabled(app))RequestRecorder(app,requestSlot(project,thread),engine) else null
        if(engine==ModelEngine.Codex && online){
            val binding=ChatBinding(timeline.prefs,thread)
            val previous=binding.load(scope,timeline.history(transcript,limit))
            if(previous.isNotBlank()){
                val agent=CodexAgent(app,endpoint,model,credential)
                try {
                    agent.recorder=recorder()
                    agent.configure(CodexSession(previous,true,CodexOperation.Compact,
                        projectKey=chatDigest(project),onUsage=onUsage))
                    withContext(Dispatchers.IO){agent.next(JSONArray(),emptySet(),null)}
                    return "Codex 已确认压缩 · 原始对话已保留"
                }finally{agent.finishExchange()}
            }
            val result=timeline.compactHistory(transcript,limit)
            return "没有匹配的 Codex 存档 · "+result.message
        }
        if(!online)return timeline.compactHistory(transcript,limit).message
        return timeline.compactHistory(transcript,limit){messages->
            Agent(endpoint,model,credential).use {agent->
                agent.recorder=recorder()
                val answer=agent.next(messages,emptySet(),null)
                if(answer.isNull("content") || answer.has("tool_calls"))null else answer.optString("content")
            }
        }.message
    }
}
