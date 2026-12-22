package com.alky.aide

import org.json.JSONObject

// Plans describe intent, never a queue of raw touch coordinates. All steps are
// checked before the first action and resolved against a new ticket at dispatch.
internal data class SkyStep(val op:String,val value:String)

internal object SkyPlan {
    private val navigation=setOf("搜索","查找","返回","下一页","上一页","更多选项","Search","Find","Next","Previous","Back","More options")
    private val clockTabs=setOf("时钟","闹钟","秒表","定时器","添加城市","Clock","Alarm","Stopwatch","Timer","Add city")
    private val clocks=setOf("com.google.android.deskclock","com.android.deskclock")
    private val queryIntent=Regex("搜索|查找|搜一下|search|find",RegexOption.IGNORE_CASE)
    fun isSearch(task:String)=queryIntent.containsMatchIn(task)
    const val hint="""For multi-step tasks output a SINGLE JSON plan. Use {"status":"plan","frame":"current frame ID","steps":[["see","visible evidence"],["tap","exact navigation label"],["type","literal search query"],["see","query"],["open","package ID"],["calc","integer expression ending in ="]]}. Include only needed steps (2 to 10). Use exact localized labels, not coordinates. You may anticipate upcoming navigation labels explicitly named by the user. Allowed taps: Search, Find, Next, Previous, Back, More options or their Chinese labels, and Clock tabs or Add city. Type only a literal query from the task into a focused search box, immediately followed by see of that query. See checks a substring in visible non-input labels. Open only listed task packages. Calc only for an empty calculator using digits and + - × ÷ =. Stop the plan before any uncertain step. Each step uses a fresh screen locally. After success verify normally. """

    fun parse(reply:String,frame:SkyFrame,task:String,pkg:String,apps:List<SkyTarget>,allowCalc:Boolean):List<SkyStep>? {
        val data=runCatching {JSONObject(reply.trim().removePrefix("```json").removeSuffix("```").trim())}.getOrNull()
        if(data?.optString("status")!="plan")return null
        val array=data.optJSONArray("steps") ?: return emptyList()
        if(data.opt("frame")!=frame.id || array.length() !in 2..10)return emptyList()
        var target=pkg
        val steps=mutableListOf<SkyStep>()
        for(i in 0 until array.length()){
            val row=array.optJSONArray(i) ?: return emptyList()
            val value=row.opt(1) as? String ?: return emptyList()
            if(row.length()!=2 || value.length !in 1..80 || value.isBlank() || value.any(Char::isISOControl) ||
                sensitiveLabel.containsMatchIn(value))return emptyList()
            val op=row.optString(0)
            when(op){
                "tap"->if(value !in navigation && !(target in clocks && value in clockTabs))return emptyList()
                "type"->if(!queryIntent.containsMatchIn(task) || !task.contains(value) ||
                    runCatching {SkyDeviceRules.validateText(value)}.isFailure)return emptyList()
                "see"->Unit
                "open"->target=apps.resolveApp(value)?.pkg ?: return emptyList()
                "calc"->if(!allowCalc || target !in calculatorPackages || i!=array.length()-1 ||
                    !SkyKeypad.valid(value))return emptyList()
                else->return emptyList()
            }
            steps+=SkyStep(op,value)
        }
        if(steps.all {it.op=="see"} || steps.distinct().size!=steps.size)return emptyList()
        for((i,step) in steps.withIndex()){
            if(step.op=="type" && steps.getOrNull(i+1)!=SkyStep("see",step.value))return emptyList()
        }
        return steps
    }

    fun evidence(frame:SkyFrame,value:String)=frame.controls.lineSequence()
        .map {it.substringAfter("] ","").trim()}.firstOrNull {it!="[input]" && it.contains(value,true)}
}
