package com.alky.aide

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SkyBinding(val project:String,val thread:String){
    companion object {
        fun current(context:Context):SkyBinding {
            val project=context.getSharedPreferences("projects",0).getString("active","default") ?: "default"
            val prefs=context.getSharedPreferences(projectPrefs(project),0)
            return SkyBinding(project,prefs.getString("chatThread","first") ?: "first")
        }
    }
    fun currentTask(context:Context):String {
        val chat=context.getSharedPreferences(projectPrefs(project),0).getString("chat","").orEmpty()
        return chatLines(chat).lastOrNull {it.text.startsWith("你 · ")}?.text
            ?.removePrefix("你 · ")?.removePrefix("/device ")?.take(1200).orEmpty()
    }
    suspend fun record(context:Context,task:String,result:String)=withContext(Dispatchers.Main.immediate){
        if(current(context)!=this@SkyBinding || task.isBlank())return@withContext
        val prefs=context.getSharedPreferences(projectPrefs(project),0)
        val before=prefs.getString("chat","").orEmpty()
        val pair=encodeChatLine("你 · "+task)+"\n\n"+encodeChatLine("助手 · phone-use · "+result.removePrefix("助手 · "))
        prefs.edit().putString("chat",if(before.isEmpty())pair else before+"\n\n"+pair)
            .putLong("seen."+thread,System.currentTimeMillis()).apply()
    }
}
