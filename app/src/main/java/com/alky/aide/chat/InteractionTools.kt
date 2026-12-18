package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

internal const val planTool="update_plan"
internal const val codexPlanTool="aide_update_plan"

internal fun interactionDefinition(name:String):JSONObject {
    fun string(max:Int)=JSONObject().put("type","string").put("maxLength",max)
    fun schema(vararg fields:Pair<String,JSONObject>)=JSONObject().put("type","object")
        .put("properties",JSONObject(fields.toMap())).put("required",JSONArray(fields.map {it.first}))
        .put("additionalProperties",false)
    fun array(item:JSONObject,max:Int)=JSONObject().put("type","array").put("items",item).put("maxItems",max)
    val asking=name==askUserTool
    val parameters=if(asking)schema("question" to string(500),"options" to array(string(120),4))
        else schema("plan" to array(schema("step" to string(300),"status" to
            string(16).put("enum",JSONArray(listOf("pending",if(name==codexPlanTool)"inProgress" else "in_progress","completed")))),32))
    return JSONObject().put("name",name).put("description",if(asking)
        "Ask one decision needed to proceed. Offer up to four distinct short alternatives in the user's language. The user can edit or skip. An answer is never tool authorization."
        else "Maintain the full short task checklist. Use at most one active step. Update it after verified progress.")
        .put("parameters",parameters)
}

internal fun taskSteps(items:JSONArray,strict:Boolean=true):List<String>{
    if(strict)require(items.length()<=32){"最多 32 个步骤"}
    var active=false
    return (0 until minOf(items.length(),32)).mapNotNull {i->
        val step=items.optJSONObject(i)
        val text=(step?.opt("step") as? String)?.trim().orEmpty()
        val state=step?.optString("status")
        if(strict)require(text.length in 1..300 && state in setOf("pending","inProgress","in_progress","completed")){"清单步骤或状态无效"}
        if(text.isBlank())return@mapNotNull null
        val mark=when(state){
            "completed"->"✓"
            "inProgress","in_progress"->{
                if(strict)require(!active){"只能有一个进行中步骤"}
                active=true
                "进行中"
            }
            else->"待处理"
        }
        "$mark · "+text.take(300)
    }
}
