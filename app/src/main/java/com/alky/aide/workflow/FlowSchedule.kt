package com.alky.aide

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal data class FlowSchedule(
    val kind:String="off",
    val hour:Int=9,
    val minute:Int=0,
    val interval:Int=60
) {
    init {
        require(kind in setOf("off","daily","weekdays","interval")) { "未知定时规则" }
        require(hour in 0..23 && minute in 0..59) { "时间超出范围" }
        require(interval in 15..1440) { "间隔需为 15 至 1440 分钟" }
    }
}

internal fun FlowSchedule.encode():String = JSONObject().put("kind",kind)
    .put("hour",hour).put("minute",minute).put("interval",interval).toString()

internal fun decodeSchedule(raw:String):FlowSchedule = runCatching {
    val json=JSONObject(raw)
    // JSONObject.getInt coerces fractional and string values. A malformed
    // record must not silently enable an automatic send at the wrong time.
    FlowSchedule(json.getString("kind"),json.get("hour") as Int,json.get("minute") as Int,json.get("interval") as Int)
}.getOrDefault(FlowSchedule())

internal fun FlowSchedule.label():String = when(kind) {
    "daily" -> "每天 %02d:%02d".format(Locale.ROOT,hour,minute)
    "weekdays" -> "周一至五 %02d:%02d".format(Locale.ROOT,hour,minute)
    "interval" -> if(interval%60==0)"每 ${interval/60} 小时" else "每 $interval 分钟"
    else -> "手动运行"
}

// Anchor intervals to the scheduled slot, not to completion. A delayed job runs
// once, then skips missed slots instead of flooding the conversation on wake.
internal fun FlowSchedule.nextTime(now:Long, zone:ZoneId=ZoneId.systemDefault(), previous:Long?=null):Long {
    require(kind!="off")
    if(kind=="interval"){
        val period=interval*60_000L
        val anchor=previous?.takeIf { it in 0L..now } ?: now
        return anchor + ((now-anchor)/period+1)*period
    }
    var date=Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    while(true) {
        // atZone moves a skipped local time across the DST gap and chooses
        // only the earlier offset during an overlap.
        val due=date.atTime(hour,minute).atZone(zone).toInstant().toEpochMilli()
        if(due>now && (kind=="daily" || date.dayOfWeek.value<=DayOfWeek.FRIDAY.value)) return due
        date=date.plusDays(1)
    }
}
