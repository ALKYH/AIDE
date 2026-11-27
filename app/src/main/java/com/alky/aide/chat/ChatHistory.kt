package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable fun ChatHistory(prefs:SharedPreferences,transcript:String,dismiss:()->Unit,change:(String)->Unit){
    val current=prefs.getString("chatThread","first") ?: "first"
    val recent=remember(prefs,current,transcript){
        val chats=prefs.all.filterKeys {it.startsWith("thread.")}.mapKeys {it.key.removePrefix("thread.")}.mapValues {it.value.toString()}.toMutableMap()
        chats[current]=transcript
        chats.entries.sortedWith(compareByDescending<Map.Entry<String,String>>{it.key==current}
            .thenByDescending {prefs.getLong("seen."+it.key,0)}.thenBy {it.key})
    }
    fun select(id:String,text:String){
        val edit=prefs.edit().putString("thread.$current",transcript).putString("thread.$id",text)
            .putString("chatThread",id).putString("chat",text)
        if(!prefs.contains("seen.$current"))edit.putLong("seen.$current",System.currentTimeMillis()-1)
        edit.putLong("seen.$id",System.currentTimeMillis()).apply()
        change(text);dismiss()
    }
    LazyColumn(Modifier.fillMaxSize()){
        item {WorkspacePanelHeader("最近对话",null){ActionIcon("plus","新对话"){select(UUID.randomUUID().toString(),"")}}}
        items(recent,key={it.key}){(id,body)->
            val title=body.lineSequence().firstOrNull {it.startsWith("你 · ")}?.removePrefix("你 · ")?.take(50) ?: "新对话"
            val last=body.lineSequence().filter {it.startsWith("你 · ") || it.startsWith("助手 · ")}.lastOrNull()
                ?.substringAfter(" · ")?.trim()?.take(70)?.takeUnless {it==title}
            val summary=listOfNotNull("当前对话".takeIf {id==current},last).joinToString(" · ").ifEmpty {null}
            top.yukonga.miuix.kmp.basic.BasicComponent(title=title,summary=summary,onClick={select(id,body)},
                startAction={Box(Modifier.padding(end=10.dp)){Glyph("chat",18)}},endActions={if(id==current)Glyph("check",18)})
        }
    }
}
