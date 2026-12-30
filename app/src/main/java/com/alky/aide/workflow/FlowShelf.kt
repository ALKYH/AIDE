package com.alky.aide

import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class SavedFlow(
    val id:String,
    val spec:FlowSpec,
    val schedule:FlowSchedule=FlowSchedule(),
    val report:FlowReport?=null,
    val thread:String=id
)

internal data class FlowReport(
    val time:Long,
    val state:String,
    val message:String,
    val sent:Int,
    val timed:Boolean,
    val cards:Map<String,Pair<String,String>>
) {
    fun json()=JSONObject().put("time",time).put("state",state).put("message",message)
        .put("sent",sent).put("timed",timed).put("cards",JSONObject().also { map ->
            cards.forEach { (id,details)-> map.put(id,JSONArray().put(details.first).put(details.second)) }
        })

    companion object {
        fun read(data:JSONObject):FlowReport {
            val cards=data.getJSONObject("cards")
            return FlowReport(data.getLong("time"),data.getString("state"),data.getString("message"),
                data.getInt("sent"),data.optBoolean("timed"),cards.keys().asSequence().associateWith {
                    val row=cards.getJSONArray(it)
                    row.getString(0) to row.getString(1)
                })
        }
    }
}

// Legacy and standalone flows own a thread with the same UUID. Chat-created
// definitions can share one thread, but never a report or an alarm key.
internal class FlowShelf(context:Context,val project:String) {
    internal val app=context.applicationContext
    val store:SharedPreferences=app.getSharedPreferences("workflows."+project,Context.MODE_PRIVATE)
    val chat:SharedPreferences=app.getSharedPreferences(projectPrefs(project),Context.MODE_PRIVATE)
    fun ids():List<String> {
        val ids=JSONArray(store.getString("ids","[]"))
        return List(ids.length()) { ids.getString(it) }
    }
    fun get(id:String):SavedFlow? {
        val raw=store.getString("item.$id",null) ?: return null
        val row=JSONObject(raw)
        val report=store.getString("report.$id",null)?.let {runCatching { FlowReport.read(JSONObject(it)) }.getOrNull()}
        return SavedFlow(id,FlowDsl.draft(row.getString("spec")),decodeSchedule(row.getString("schedule")),report,row.optString("thread",id))
    }
    fun title(id:String)=store.getString("name.$id","").orEmpty()
    fun select(id:String){store.edit().putString("selected",id).apply()}
    fun create(spec:FlowSpec,thread:String?=null):String {
        require(ids().size<100){"最多保存 100 个工作流"}
        val id=UUID.randomUUID().toString()
        save(SavedFlow(id,spec,thread=thread ?: id))
        return id
    }
    fun initialize(){
        if(!store.contains("ids"))create(FlowSpec("工作区速览",listOf(
            FlowNode(title="了解助手",prompt="查看助手能力"),
            FlowNode(title="梳理项目结构",prompt=overviewPrompt)
        )))
    }
    fun save(flow:SavedFlow) {
        val id=flow.id
        require(flow.spec.name.isNotBlank() && flow.spec.name.length<=64){"请输入 1 至 64 个字符的名称"}
        require(flow.thread=="first" || UUID.fromString(flow.thread).toString()==flow.thread){"无效的对话标识"}
        val value=JSONObject().put("spec",FlowDsl.encode(flow.spec)).put("schedule",flow.schedule.encode())
            .put("thread",flow.thread).toString()
        val ids=ids()
        val edit=store.edit().putString("item.$id",value).putString("name.$id",flow.spec.name)
            .putString("selected",id)
        if(id !in ids)edit.putString("ids",JSONArray(ids+id).toString())
        if(flow.report==null)edit.remove("report.$id")
        edit.apply()
        if(flow.thread==id)chat.edit().putString("workflow.name.$id",flow.spec.name).apply()
        WorkflowLaunchers.changed(app,project,id)
    }
    fun report(id:String,report:FlowReport){
        if(store.contains("item.$id"))store.edit().putString("report.$id",report.json().toString()).apply()
        WorkflowLaunchers.changed(app,project,id)
    }
    fun delete(id:String){
        val rest=ids()-id
        store.edit().remove("item.$id").remove("report.$id").remove("name.$id")
            .putString("ids",JSONArray(rest).toString()).putString("selected",rest.firstOrNull().orEmpty()).apply()
        WorkflowLaunchers.changed(app,project,id)
    }
    fun text(id:String)=chat.getString(if(chat.getString("chatThread","first")==id)"chat" else "thread.$id","").orEmpty()
    fun activate(id:String,old:String):String {
        val current=chat.getString("chatThread","first") ?: "first"
        if(id==current)return old
        val transcript=text(id)
        val edit=chat.edit().putString("thread.$current",old)
            .putString("thread.$id",transcript).putString("chatThread",id).putString("chat",transcript)
            .putLong("seen.$id",System.currentTimeMillis())
        if(!chat.contains("seen.$current"))edit.putLong("seen.$current",System.currentTimeMillis()-1)
        edit.apply()
        return transcript
    }

    // Called on the main dispatcher together with Studio's thread switches.
    fun append(id:String,body:String,turn:String?=null){
        val before=text(id)
        val row=encodeChatLine(body)
        val next=if(before.isEmpty()) row else before+"\n\n"+row
        val edit=chat.edit().putLong("seen.$id",System.currentTimeMillis()).putString("thread.$id",next)
        if(chat.getString("chatThread","first")==id)edit.putString("chat",next)
        if(turn!=null)edit.putString("turn.$id."+(if(before.isEmpty())0 else before.length+2),turn)
        edit.apply()
    }
}
