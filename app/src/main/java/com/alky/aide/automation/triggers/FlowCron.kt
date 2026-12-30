package com.alky.aide

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Numeric five-field cron. Day-of-month OR day-of-week when both fields are restricted. */
internal class FlowCron(expression:String) {
    private val fields=expression.trim().split(Regex("""\s+"""))
    init { require(expression.length<=120 && fields.size==5){"请输入 分 时 日 月 星期 共五栏"} }

    private fun field(i:Int,min:Int,max:Int):List<Int> {
        val result=sortedSetOf<Int>()
        fun number(raw:String):Int {
            require(raw.isNotEmpty() && raw.all {it in '0'..'9'}){"第 "+(i+1)+" 栏只能使用数字、*、/、- 和逗号"}
            return requireNotNull(raw.toIntOrNull()){"数字过大"}
        }
        for(term in fields[i].split(',')){
            val range=term.substringBefore('/')
            val step=if('/' in term)number(term.substringAfter('/')) else 1
            val first=if(range=="*")min else number(range.substringBefore('-'))
            val last=when{
                '-' in range -> number(range.substringAfter('-'))
                range=="*" || '/' in term -> max
                else -> first
            }
            require(first in min..max && last in first..max && step in 1..(max-min+1)){
                "第 "+(i+1)+" 栏范围 "+min+"–"+max+"，步长须为正数"
            }
            for(value in first..last step step)result+=value
        }
        return result.toList()
    }
    private val minutes=field(0,0,59)
    private val hours=field(1,0,23)
    private val days=field(2,1,31)
    private val months=field(3,1,12)
    private val weekdays=field(4,0,7).map {it%7}
    private val bothRestricted=fields[2]!="*" && fields[4]!="*"
    init {
        require(bothRestricted || months.any {month->days.first()<=YearMonth.of(2000,month).lengthOfMonth()}){
            "月份中没有指定日期"
        }
    }
    private fun matches(date:LocalDate):Boolean {
        val monthDay=date.dayOfMonth in days
        val weekDay=date.dayOfWeek.value%7 in weekdays
        return date.monthValue in months && if(bothRestricted)monthDay || weekDay else monthDay && weekDay
    }
    fun next(now:Long,zone:ZoneId):Long {
        val local=Instant.ofEpochMilli(now).atZone(zone)
        val start=local.toLocalDate()
        // A skipped leap year at a century boundary can leave an eight year gap.
        var date=start
        while(date<=start.plusYears(9)){
            if(matches(date))for(hour in hours){
                if(date==start && hour<local.hour)continue
                for(minute in minutes){
                    if(date==start && hour==local.hour && minute<=local.minute)continue
                    val wall=date.atTime(hour,minute)
                    // Cron skips nonexistent times. During an overlap only the earlier offset counts.
                    val offset=zone.rules.getValidOffsets(wall).firstOrNull() ?: continue
                    val candidate=wall.toInstant(offset).toEpochMilli()
                    if(candidate>now)return candidate
                }
            }
            date=date.plusDays(1)
        }
        error("九年内找不到有效的触发时间")
    }
}
