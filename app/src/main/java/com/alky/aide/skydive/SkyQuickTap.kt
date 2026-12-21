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
        if(!label.equals(SkyDeviceRules.buttonAt(frame.controls,x,y),true) ||
            SkyDeviceRules.restrictedTap(frame.controls,x,y))return null
        return JSONObject().put("frame",frame.id).put("x",x).put("y",y)
    }
}
