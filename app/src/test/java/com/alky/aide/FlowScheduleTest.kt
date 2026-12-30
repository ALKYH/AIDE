package com.alky.aide

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class FlowScheduleTest {
    private val china=ZoneId.of("Asia/Shanghai")
    private val east=ZoneId.of("America/New_York")
    private fun at(utc:String)=Instant.parse(utc).toEpochMilli()

    @Test fun rulesRoundTripAndUnknownValuesDoNotEnableAutomation(){
        for(mode in listOf("off","daily","weekdays","interval")){
            val plan=FlowSchedule(mode,23,59,45)
            assertEquals(plan,decodeSchedule(plan.encode()))
        }
        assertEquals(FlowSchedule(),decodeSchedule(""))
        assertEquals(FlowSchedule(),decodeSchedule("""{"kind":"daily"}"""))
        assertEquals(FlowSchedule(),decodeSchedule("""{"kind":"daily","hour":9.1,"minute":0,"interval":15}"""))
        assertEquals(FlowSchedule(),decodeSchedule(FlowSchedule("daily").encode().replace("daily","invalid")))
        assertThrows(IllegalArgumentException::class.java){FlowSchedule("interval",interval=14)}
        assertThrows(IllegalArgumentException::class.java){FlowSchedule("daily",24)}
        assertThrows(IllegalArgumentException::class.java){FlowSchedule().nextTime(0)}
    }

    @Test fun eventTriggersOnlyWatchAProjectFileAndSharesNeverArmAnAlarm(){
        val share=FlowSchedule("share")
        assertEquals(share,decodeSchedule(share.encode()))
        assertFalse(share.scheduled)
        assertThrows(IllegalArgumentException::class.java){share.nextTime(0)}
        val file=FlowSchedule("file",interval=15,watch="data/记录.txt")
        assertEquals(file,decodeSchedule(file.encode()))
        assertEquals(900000L,file.nextTime(0))
        listOf("",".git/config","../a","/system/x","a//b","a/./b","x\\y").forEach {path->
            assertThrows(IllegalArgumentException::class.java){file.copy(watch=path)}
        }
    }

    @Test fun wallTimeIsLocalAndStrictlyInTheFuture(){
        val daily=FlowSchedule("daily",9,5)
        assertEquals("每天 09:05",daily.label())
        val due=at("2026-01-02T01:05:00Z")
        assertEquals(due,daily.nextTime(due-1,china))
        assertEquals(at("2026-01-03T01:05:00Z"),daily.nextTime(due,china))
        assertEquals(at("2026-01-02T14:05:00Z"),daily.nextTime(due,east))
    }

    @Test fun weekdaysSkipFridayAfterTheSlotAndTheWeekend(){
        val rule=FlowSchedule("weekdays",9,0)
        val monday=at("2026-01-05T01:00:00Z")
        for(day in listOf("02","03","04")){
            assertEquals(monday,rule.nextTime(at("2026-01-${day}T01:00:00Z"),china))
        }
    }

    @Test fun delayedIntervalsKeepTheAnchorWithoutReplayingMissedPrompts(){
        val rule=FlowSchedule("interval",interval=15)
        val slot=at("2026-06-03T00:15:00Z")
        val now=at("2026-06-03T03:42:00Z")
        assertEquals(at("2026-06-03T03:45:00Z"),rule.nextTime(now,china,slot))
        assertEquals(at("2026-06-03T03:57:00Z"),rule.nextTime(now,east))
        assertEquals(at("2026-06-03T00:30:00Z"),rule.nextTime(slot,east,slot))
    }

    @Test fun daylightSavingGapsAndRepeatsProduceOnlyOneLocalSlot(){
        val skipped=FlowSchedule("daily",2,30)
        assertEquals(at("2025-03-09T07:30:00Z"),skipped.nextTime(at("2025-03-09T06:00:00Z"),east))
        val repeated=FlowSchedule("daily",1,30)
        val first=at("2025-11-02T05:30:00Z")
        assertEquals(first,repeated.nextTime(first-1,east))
        assertEquals(at("2025-11-03T06:30:00Z"),repeated.nextTime(first,east))
    }
}
