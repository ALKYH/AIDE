package com.alky.aide

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal val weeklyTriggers=(1..7).associate {it.toString() to "周"+"一二三四五六日"[it-1]}
internal val chatTriggers=linkedMapOf("success" to "任务完成","failed" to "任务失败","tool_failed" to "工具失败")
internal val deviceTriggers=linkedMapOf("charge" to "开始充电","unplug" to "停止充电","network" to "网络变化",
    "wifi" to "连接 Wi-Fi","bluetooth" to "蓝牙连接","disconnect" to "蓝牙断开")
internal val gitTriggers=linkedMapOf("commit" to "提交变化","branch" to "切换分支","changes" to "工作区变更")
internal val fileTriggers=linkedMapOf("changed" to "新增或修改","created" to "仅新增","modified" to "仅修改","deleted" to "仅删除","any" to "任一变化")
internal val shareTriggers=linkedMapOf("files" to "任意文件","image" to "图片","text" to "文本","url" to "网址")
internal val hookTriggers=linkedMapOf("intent" to "Intent","webhook" to "Webhook")

internal data class FlowSchedule(
    val kind:String="off",
    val hour:Int=9,
    val minute:Int=0,
    val interval:Int=60,
    val watch:String="",
    val event:String="",
    val source:String=""
) {
    init {
        require(hour in 0..23 && minute in 0..59) { "时间超出范围" }
        require(interval in 15..1440) { "间隔需为 15 至 1440 分钟" }
    }
    val delivery=WorkflowTriggerRegistry[kind].resolve(this)
    val calendar get()=delivery==TriggerDelivery.Calendar
    val sampled get()=delivery==TriggerDelivery.Sample
    val passive get()=delivery==TriggerDelivery.Signal
    val fileEvent get()=event.ifEmpty {"changed"}
}

internal fun validWatch(path:String)=path.length in 1..192 && path.split('/').all {
    it.isNotBlank() && it!="." && it!=".." && !it.equals(".git",true) && it.none {c->c.isISOControl() || c=='\\'}
}

internal val FlowSchedule.scheduled get()=delivery!=TriggerDelivery.Manual

internal fun FlowSchedule.encode():String = JSONObject().put("kind",kind)
    .put("hour",hour).put("minute",minute).put("interval",interval).put("watch",watch).put("event",event).put("source",source).toString()

internal fun decodeSchedule(raw:String):FlowSchedule = runCatching {
    val json=JSONObject(raw)
    // JSONObject.getInt coerces fractional and string values. A malformed
    // record must not silently enable an automatic send at the wrong time.
    fun optional(key:String)=if(json.has(key))json.get(key) as String else ""
    FlowSchedule(json.get("kind") as String,json.get("hour") as Int,json.get("minute") as Int,json.get("interval") as Int,
        optional("watch"),optional("event"),optional("source"))
}.getOrDefault(FlowSchedule())

internal fun FlowSchedule.label():String = when(kind) {
    "share" -> if(event.isBlank() || event=="files")"接收分享" else shareTriggers.getValue(event)+"分享"
    "cron" -> "Cron 定时"
    "git" -> gitTriggers.getValue(event)
    "device" -> deviceTriggers.getValue(event)
    "chat" -> chatTriggers.getValue(event)
    "hook" -> hookTriggers.getValue(event)
    "directory" -> "目录变化"
    "file" -> "文件变化"
    "daily" -> "每天 %02d:%02d".format(Locale.ROOT,hour,minute)
    "weekly" -> "每"+weeklyTriggers.getValue(event)+" %02d:%02d".format(Locale.ROOT,hour,minute)
    "weekdays" -> "周一至五 %02d:%02d".format(Locale.ROOT,hour,minute)
    "interval" -> if(interval%60==0)"每 ${interval/60} 小时" else "每 $interval 分钟"
    else -> "手动运行"
}

// Anchor intervals to the scheduled slot, not to completion. A delayed job runs
// once, then skips missed slots instead of flooding the conversation on wake.
internal fun FlowSchedule.nextTime(now:Long, zone:ZoneId=ZoneId.systemDefault(), previous:Long?=null):Long {
    require(scheduled && !passive)
    if(kind=="cron")return FlowCron(source).next(now,zone)
    if(kind=="interval" || sampled){
        val period=interval*60_000L
        val anchor=previous?.takeIf { it in 0L..now } ?: now
        return anchor + ((now-anchor)/period+1)*period
    }
    var date=Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    while(true) {
        // atZone moves a skipped local time across the DST gap and chooses
        // only the earlier offset during an overlap.
        val due=date.atTime(hour,minute).atZone(zone).toInstant().toEpochMilli()
        val matches=when(kind){
            "weekly" -> date.dayOfWeek.value==event.toInt()
            "weekdays" -> date.dayOfWeek.value<=DayOfWeek.FRIDAY.value
            else -> true
        }
        if(due>now && matches)return due
        date=date.plusDays(1)
    }
}
