package com.alky.aide

import com.alky.aide.engine.FlowNode
import com.alky.aide.engine.FlowSpec

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Two independent invocations. No running Activity, instrumentation, foreground
 * service or forced JobScheduler command is required between arm and verify. */
class FlowClockTest {
    @Test fun dailyAlarmStartsAColdWorker(){
        val test=InstrumentationRegistry.getInstrumentation()
        val app=test.targetContext
        val stage=InstrumentationRegistry.getArguments().getString("clockProbe")
        assumeTrue(Build.HARDWARE=="ranchu" && stage in setOf("arm","verify"))
        val shelf=FlowShelf(app,"default")
        val prefs=shelf.chat
        check(!prefs.contains("url") && prefs.getString("chatModel",offlineModel)==offlineModel)
        val marker=app.getSharedPreferences("test-clock",0)
        if(stage=="arm"){
            check(!prefs.contains("chat") && shelf.ids().isEmpty() && !marker.contains("id"))
            val now=ZonedDateTime.now()
            val at=now.plusSeconds(80).withSecond(0).withNano(0)
            val rule=FlowSchedule("daily",hour=at.hour,minute=at.minute)
            val id=shelf.create(FlowSpec("时钟检查",listOf(FlowNode(prompt=overviewPrompt))))
            shelf.save(checkNotNull(shelf.get(id)).copy(schedule=rule))
            assertTrue(shelf.store.edit().commit())
            assertTrue(prefs.edit().putBoolean("execution.auto",true).putString("toolGroups","文件读取").commit())
            FlowAlarms.sync(app,"default",id,rule)
            val due=checkNotNull(FlowAlarms.status(app,"default").nextDue)
            assertTrue(marker.edit().putString("id",id).putLong("due",due).commit())
        }else{
            val id=checkNotNull(marker.getString("id",null))
            val due=marker.getLong("due",0)
            val report=checkNotNull(shelf.get(id)?.report)
            assertEquals("success",report.state)
            assertTrue(report.timed && report.time>=due && report.sent==1)
            assertTrue("README.md" in shelf.text(id))
            assertTrue(prefs.all.keys.count {it.startsWith("call.")}==1)
            assertTrue(checkNotNull(FlowAlarms.status(app,"default").nextDue)>due)
            assertNull(FlowRuns.live)
            assertNull(FlowChatGate.host)
            FlowAlarms.sync(app,"default",id,FlowSchedule())
            shelf.delete(id)
            marker.edit().clear().commit()
        }
    }
}
