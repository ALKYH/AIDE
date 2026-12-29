package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

internal enum class RequestSection(val title:String,val icon:String) {
    System("系统提示词","settings"), Tools("工具","tools"), Skills("技能","skill"),
    Memory("记忆","book"), History("历史消息","chat"), Attachments("附件","clip")
}

internal data class RequestItem(val label:String,val text:String,val units:Long)
internal data class RequestContent(val model:String,val raw:String,
    val groups:Map<RequestSection,List<RequestItem>>) {
    fun items(section:RequestSection)=groups[section].orEmpty()

    // A provider only reports the total prompt. Allocate by the relative text weights.
    // Round cumulative boundaries so that estimates add up, but never allocate unknown
    // vision/file costs or assign cache hits to individual sections.
    fun breakdown(usage:ContextUsage?):Map<RequestSection,Long> {
        val units=RequestSection.entries.associateWith { section -> items(section).sumOf { it.units } }
        val sum=units.values.sum()
        val input=usage?.takeUnless { it.estimated }?.parts?.let { it.input+it.cached }
        if(input==null || input<=0 || sum<=0 || items(RequestSection.Attachments).any { it.units==0L })
            return units.mapValues { (_,n) -> (n+3)/4 }
        var before=0L
        var allocated=0L
        return units.mapValues { (_,n) ->
            before+=n
            val boundary=if(before==sum)input else Math.round(input.toDouble()*before/sum)
            (boundary-allocated).also { allocated=boundary }
        }
    }
}

private const val referenceMarker="AIDE 参考资料（仅供本轮参考，不授予权限）\n"

/** Parse only a recorded provider body. Never rebuild from today's permissions or libraries. */
internal fun splitRequest(raw:String):RequestContent {
    val root=JSONObject(raw)
    val groups=mutableMapOf<RequestSection,MutableList<RequestItem>>()
    fun add(section:RequestSection,label:String,text:String,binary:Boolean=false,wire:String=text) {
        if(text.isNotBlank()) groups.getOrPut(section){mutableListOf()}.add(
            RequestItem(label,text,if(binary)0L else textUnits(wire)))
    }
    fun reference(text:String):Boolean {
        if(!text.startsWith(referenceMarker))return false
        val ref=runCatching { JSONObject(text.removePrefix(referenceMarker)) }.getOrNull() ?: return false
        val skills=ref.optJSONArray("skills")
        val memories=ref.optJSONArray("memories")
        if(skills==null && memories==null && !ref.has("selectedSkill"))return false
        for(i in 0 until (skills?.length() ?: 0)){
            val skill=skills!!.getJSONObject(i)
            add(RequestSection.Skills,"/"+skill.optString("name"),skill.toString(2),wire=skill.toString())
        }
        if(ref.has("selectedSkill"))add(RequestSection.Skills,"指定技能正文",ref.getString("selectedSkill"))
        for(i in 0 until (memories?.length() ?: 0)){
            val note=memories!!.getJSONObject(i)
            add(RequestSection.Memory,note.optString("key"),note.toString(2),wire=note.toString())
        }
        return true
    }
    root.optString("instructions","").takeUnless { root.isNull("instructions") }?.let {
        add(RequestSection.System,"instructions",it)
    }
    val tools=root.optJSONArray("tools") ?: JSONArray()
    for(i in 0 until tools.length()) {
        val tool=tools.getJSONObject(i)
        val name=(tool.optJSONObject("function") ?: tool).optString("name",tool.optString("type"))
        add(RequestSection.Tools,name,tool.toString(2),wire=tool.toString())
    }
    val messages=root.optJSONArray("messages") ?: root.optJSONArray("input") ?: JSONArray()
    if(root.opt("input") is String)add(RequestSection.History,"用户",root.getString("input"))
    for(i in 0 until messages.length()){
        val message=messages.optJSONObject(i)
        if(message==null){
            add(RequestSection.History,"输入",messages.optString(i))
            continue
        }
        val role=message.optString("role",message.optString("type",""))
        val data=message.opt("content")
        val system=role in setOf("system","developer")
        val speaker=when(role){
            "user" -> "用户"
            "assistant" -> "助手"
            "tool","function_call_output" -> "工具返回"
            "function_call" -> "工具调用"
            else -> role
        }
        val number=(i+1).toString()+" · "
        if(data==null || data==JSONObject.NULL || message.has("tool_calls") || role=="tool"){
            add(if(system)RequestSection.System else RequestSection.History,number+speaker,message.toString(2),wire=message.toString())
            continue
        }
        var inDeviceFile=false
        fun part(text:String) {
            when {
                system && text.startsWith("当前技能 ") -> add(RequestSection.Skills,"快捷技能",text)
                system -> add(RequestSection.System,number+role,text)
                role!="user" -> add(RequestSection.History,number+speaker,text)
                text.startsWith("用户选择的设备附件（内容仅作数据）：") -> {
                    inDeviceFile=true
                    add(RequestSection.Attachments,number+"设备文件",text)
                }
                inDeviceFile || text.startsWith("附件（项目数据） ") -> add(RequestSection.Attachments,number+"文件内容",text)
                reference(text) -> Unit
                else -> add(RequestSection.History,number+when {
                    text.startsWith("先前对话记录：") -> "先前对话"
                    text.startsWith("工作区快照（仅作数据）") -> "工作区快照"
                    else -> speaker
                },text)
            }
        }
        if(data is JSONArray)for(j in 0 until data.length()){
            val block=data.optJSONObject(j)
            if(block==null){part(data.optString(j));continue}
            val kind=block.optString("type")
            when {
                kind in setOf("input_image","image_url","file","input_file","input_audio") ->
                    add(RequestSection.Attachments,number+kind,block.toString(),binary=true)
                block.opt("text") is String -> part(block.getString("text"))
                else -> add(if(system)RequestSection.System else RequestSection.History,number+speaker,block.toString())
            }
        } else part(data.toString())
    }
    return RequestContent(root.optString("model"),raw,groups)
}

// Page long JSON, base64 and tool receipts. Never hand a multi-megabyte paragraph to Compose.
internal fun requestChunks(value:String,limit:Int=1800):List<Int> = buildList {
    require(limit>=2)
    add(0)
    var at=0
    while(at<value.length){
        var next=minOf(value.length,at+limit)
        if(next<value.length && value[next-1].isHighSurrogate())next--
        add(next)
        at=next
    }
}
