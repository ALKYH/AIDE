package com.alky.aide

import org.json.JSONObject

// A narrow local grammar. Never guess a coordinate, click a partial match or
// hand a partially executed sequence back to a model for another attempt.
internal data class SkyQuickTap(val label:String,val count:Int){
    companion object {
        private val command=Regex("""(?:点击|点按|tap\s+|click\s+)\s*([\p{L}\p{N}_.-]{1,18}?)(?:\s*([1-9][0-9]{0,3})\s*次)?[。！!]?""",RegexOption.IGNORE_CASE)
        private val button=Regex("""button \[(\d+),(\d+),(\d+),(\d+)] (.+)""")
        fun parse(task:String)=counted(task)?.takeIf {it.count<=5}
        fun counted(task:String):SkyQuickTap? {
            val match=command.matchEntire(task.trim()) ?: return null
            return SkyQuickTap(match.groupValues[1],match.groupValues[2].toIntOrNull() ?: 1)
        }
    }
    fun resolve(frame:SkyFrame):JSONObject? {
        val m=frame.controls.lineSequence().mapNotNull {button.matchEntire(it)?.groupValues}
            .filter {it[5].equals(label,true)}.singleOrNull() ?: return null
        val x=(m[1].toInt()+m[3].toInt())/2
        val y=(m[2].toInt()+m[4].toInt())/2
        if(!frame.area.contains(x,y) || !label.equals(SkyDeviceRules.buttonAt(frame.controls,x,y),true) ||
            SkyDeviceRules.restrictedTap(frame.controls,x,y))return null
        return JSONObject().put("frame",frame.id).put("x",x).put("y",y)
    }
}

// A direct request is always user text, never a tool result or an assistant reply.
private val phonePrefix=Regex("""^(?:(?:手机操作|操作手机|phone-use|Skydive)[：:]|(?:请直接操作我的手机|请操作我的手机|帮我操作手机)[：:，, ])(.+)$""",RegexOption.IGNORE_CASE)
internal fun directPhoneTask(text:String):String?=phonePrefix.matchEntire(text.trim())
    ?.groupValues?.get(1)?.trim()?.takeIf {it.length in 1..1200}

private val launchAndTap=Regex("""^(?:打开|进入|启动|open\s+|launch\s+)\s*([^，,。；;\n]+)[，,；;]\s*(?:然后|再)?\s*(.+)$""",RegexOption.IGNORE_CASE)
internal fun SkyTarget.tapInstruction(task:String):String {
    val parts=launchAndTap.matchEntire(task.trim())?.groupValues ?: return task
    val name=parts[1].trim().trim('「','」','“','”','"')
    if(name!=pkg && !name.equals(label,true) && aliases.none {it.equals(name,true)})return task
    return if(SkyQuickTap.parse(parts[2])!=null)parts[2] else task
}

// A calculator expression is the only supported multi-key grammar. A plan
// carries labels, never cached coordinates or an instruction to another app.
internal object SkyKeypad {
    private val expression=Regex("""[0-9]{1,8}(?:[+×÷-][0-9]{1,8}){1,3}=""")
    private val operators=setOf("×","÷","+","-","=")
    // For an accessibility session allow only a literal, user-directed expression.
    // Never infer keys from display text, a model reply or a previous calculation.
    private val requested=Regex("""(?:计算|算出|calculate\b|compute\b)\s*([0-9]+(?:\s*[-×÷+*/]\s*[0-9]+){1,3})\s*=?\s*(?=$|[，。；,;!?！？」]|并|然后|并且|and\b)""",RegexOption.IGNORE_CASE)
    private val conditional=Regex("""如果|仅当|除非|不要计算|别计算|无需计算|禁止|(?:\bif\b|\bunless\b|don't|\bnot\b)""",RegexOption.IGNORE_CASE)
    fun literal(task:String):String? {
        if(conditional.containsMatchIn(task))return null
        val match=requested.findAll(task).singleOrNull() ?: return null
        val keys=match.groupValues[1].replace(Regex("""\s"""),"").replace('*','×').replace('/','÷')+"="
        return keys.takeIf(::valid)
    }
    fun available(pkg:String,frame:SkyFrame):Boolean {
        if(pkg.isBlank() || "[input]" in frame.controls ||
            frame.controls.lineSequence().any {it.startsWith("Foreground package: ") && it!="Foreground package: $pkg"})return false
        val keys=frame.controls.lineSequence().filter {it.startsWith("button ")}.map {it.substringAfter("] ")}.groupingBy {it}.eachCount()
        return operators.all {keys[it]==1} && (0..9).all {keys[it.toString()]==1} &&
            frame.controls.lineSequence().any {(it.startsWith("TextView ") || it.startsWith("view ")) && it.endsWith("] 0")}
    }
    fun valid(keys:String)=keys.length<=18 && expression.matches(keys.replace('*','×').replace('/','÷'))
    fun plan(reply:String,frame:SkyFrame,pkg:String):String? {
        val data=runCatching {JSONObject(reply.trim().removePrefix("```json").removeSuffix("```").trim())}.getOrNull()
        if(data?.optString("status")!="keypad")return null
        val keys=data.optString("keys").replace('*','×').replace('/','÷')
        if(data.opt("frame")!=frame.id || !available(pkg,frame) || !valid(keys) ||
            keys.toSet().any {SkyQuickTap(it.toString(),1).resolve(frame)==null})throw SkyPause("算式或按键与当前计算器不匹配")
        return keys
    }
}
