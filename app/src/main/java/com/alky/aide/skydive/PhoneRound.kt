package com.alky.aide

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

internal fun phoneCard(prefs:SharedPreferences,id:String):JSONObject? {
    if(id.length !in 1..64)return null
    val raw=prefs.getString("call.$id",null) ?: return null
    return runCatching {JSONObject(raw)}.getOrNull()?.takeIf {it.optString("name")==phoneTool}
}

private val richText=Regex("""!?\[([^\]]{0,200})]\([^)]*\)|(?m)^\s*(?:#{1,6}|[-*>])\s+|\*\*|__|\x60""")
private val spaces=Regex("""[\s\u2063]+""")
private val privateValue=Regex("""(?i)\b(?:sk-[a-z0-9_-]{12,}|Bearer\s+\S+|(?:api[_-]?key|token|secret|pwd)\s*[:=])""")

/** A local excerpt of visible text, never a prompt, tool payload or reasoning stream. */
internal fun phoneExcerpt(text:String,limit:Int):String {
    val source=text.take(1200).substringBefore("\n附件：").substringBefore("\n仅供定位的参考说明")
        .removePrefix("/device ").removePrefix("phone-use · ").removePrefix("Skydive · ")
        .substringBefore("\u0060\u0060\u0060").substringBefore("[AIDE笔记 ")
    if(SkyVisual.blocked(source) || privateValue.containsMatchIn(source))return "敏感内容已隐藏"
    val plain=source.replace(richText,"$1").replace(spaces," ").trim()
    if(plain.length<=limit)return plain
    return plain.take(limit).dropLastWhile {it.isHighSurrogate()}.trimEnd()+"…"
}

internal data class PhoneRound(val question:String,val answer:String="",val state:String="",
    val card:String?=null,val turn:String?=null) {
    fun refreshed(prefs:SharedPreferences):PhoneRound {
        val record=card?.let {phoneCard(prefs,it)} ?: return this
        if(turn==null || record.optString("turn")!=turn)return this
        val status=record.optString("state")
        if(status=="running")return this
        return copy(answer=phoneExcerpt(record.forToolDisplay().optString("summary"),160),state=status)
    }
}

/** Seek the last turn and read bounded snippets. Card updates never rescan
 * a long conversation. Quoted role prefixes are escaped when written. */
internal fun latestPhoneRound(prefs:SharedPreferences,thread:String):PhoneRound? {
    if(prefs.getString("chatThread","first")!=thread)return null
    val chat=prefs.getString("chat","").orEmpty()
    val start=chat.lastIndexOf("\n\n你 · ").let {if(it>=0)it+2 else 0}
    if(!chat.startsWith("你 · ",start))return null
    val turn=prefs.getString("turn.$thread.$start",null)
    if(turn!=null && prefs.getBoolean("undone.$turn",false))return null
    fun content(offset:Int):String {
        val snippet=chat.substring(offset,minOf(chat.length,offset+1200))
        return snippet.substringBefore("\n\n工具 · ").substringBefore("\n\n助手 · ")
    }
    val user=phoneExcerpt(content(start+"你 · ".length),92).ifEmpty {"本轮请求"}
    val answerAt=chat.lastIndexOf("\n\n助手 · ")
    val toolAt=chat.lastIndexOf("\n\n工具 · ")
    if(answerAt>maxOf(start,toolAt)){
        val reply=phoneExcerpt(content(answerAt+"\n\n助手 · ".length),160)
        return PhoneRound(user,reply,"reply",turn=turn)
    }
    if(toolAt>start){
        val body=content(toolAt+"\n\n工具 · ".length)
        if(body.startsWith("已补充 · "))return PhoneRound(user,phoneExcerpt(body,120),turn=turn)
        if(body.startsWith('@') && body.length in 2..65)
            return PhoneRound(user,card=body.drop(1),turn=turn).refreshed(prefs)
    }
    return PhoneRound(user,turn=turn)
}

/** Window-scoped subscription. Unregister immediately on project/thread changes,
 * including when the underlying project uses a different preferences file. */
internal class PhoneRoundObserver(private val context:Context,private val binding:SkyBinding,
    private val changed:(PhoneRound?)->Unit,private val detached:()->Unit) {
    private val prefs=context.getSharedPreferences(projectPrefs(binding.project),0)
    private val projects=context.getSharedPreferences("projects",0)
    private var last:PhoneRound?=null
    private var closed=false
    private val listener=SharedPreferences.OnSharedPreferenceChangeListener {store,key->
        if(closed)return@OnSharedPreferenceChangeListener
        val round=last
        when {
            key==null || store===projects && key=="active" || key=="chatThread" || key=="chat" ||
                key=="undone."+round?.turn -> refresh()
            round?.card!=null && key=="call."+round.card -> emit(round.refreshed(prefs))
        }
    }
    private fun emit(round:PhoneRound?){
        if(round!=last){
            last=round
            changed(round)
        }
    }
    fun start(){
        projects.registerOnSharedPreferenceChangeListener(listener)
        prefs.registerOnSharedPreferenceChangeListener(listener)
        refresh()
    }
    private fun refresh(){
        if(binding!=SkyBinding.current(context)){
            close()
            changed(null)
            detached()
        }else emit(latestPhoneRound(prefs,binding.thread))
    }
    fun close(){
        if(closed)return
        closed=true
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        projects.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
