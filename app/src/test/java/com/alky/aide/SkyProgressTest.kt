package com.alky.aide

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLException

class SkyProgressTest {
    private var now=0L
    private fun frame(n:Int)=SkyFrame("ticket$n","","Foreground package: demo\nTextView [1,2,40,20] Count = $n\nbutton [1,30,60,70] Count\n")
    private fun tap(n:Int)=SkyAction(SkyTool.Tap,"ticket$n",mapOf("x" to 30,"y" to 50),"")
    private fun done(n:Int,evidence:String="Count = $n")=JSONObject().put("frame","ticket$n")
        .put("status","done").put("result","已达目标").put("evidence",evidence).toString()
    private fun pauses(block:()->Unit){assertThrows(SkyPause::class.java){block()}}
    @Test fun verificationNeedsFreshEvidenceAndRequestedCount(){
        val task=SkyProgress("点击 Count 24 次"){now}
        assertNull(task.verdict("已完成",frame(0)))
        assertNull(task.verdict(done(0),frame(0)))
        repeat(24){n->
            task.request()
            task.before(tap(n),frame(n))
            task.record(tap(n),frame(n),frame(n+1),"demo")
            now+=15_000L
        }
        assertTrue(now>skyIdleMs)
        assertTrue(task.instructions().contains("24 already dispatched"))
        assertFalse(task.instructions().contains("ticket"))
        assertFalse(task.instructions().contains("#1 "))
        pauses {task.before(tap(24),frame(24))}
        assertNull(task.verdict(done(24),frame(24)))
        assertNull(task.verdict(done(23),frame(24)))
        assertNull(task.verdict(done(24,"Count = 2"),frame(24)))
        assertTrue(task.verdict(done(24),frame(24))!!.contains("已执行 24 步"))
    }
    @Test fun repeatedEmptyOrFabricatedAnswersPause(){
        val task=SkyProgress("查看结果"){now}
        assertNull(task.verdict("",frame(1)))
        assertNull(task.verdict("完成",frame(1)))
        assertNull(task.verdict(done(1,"demo"),frame(1)))
        pauses {task.verdict(done(1,"虚构"),frame(1))}
        task.resume()
        assertFalse(task.checking)
        pauses {task.verdict("""{"status":"blocked","reason":"等待人工处理"}""",frame(2))}
    }
    @Test fun segmentExtensionRetainsProgressAndHonorsTime(){
        val task=SkyProgress("逐项检查"){now}
        task.record(tap(0),frame(0),frame(1),"demo")
        repeat(2000){task.request()}
        now+=skySegmentMinutes*60_000L
        pauses {task.request()}
        task.resume()
        task.request()
        assertEquals(1,task.steps)
        assertEquals(2001,task.requests)
        now+=skySegmentMinutes*60_000L
        pauses {task.request()}
    }
    @Test fun ambiguousInputIsNeverRetriedOnResume(){
        val task=SkyProgress("尝试操作"){now}
        task.record(tap(0),frame(0),frame(0),"demo")
        pauses {task.before(tap(0),frame(0))}
        task.resume()
        pauses {task.before(tap(0),frame(0))}
        task.before(tap(1),frame(1))
    }
    @Test fun onlyTransientFailuresRecoverAndRetriesAreBounded(){
        assertTrue(skyTransient(IOException()))
        assertTrue(skyTransient(IllegalStateException("模型服务 HTTP 503")))
        assertFalse(skyTransient(IllegalStateException("模型服务 HTTP 401")))
        assertFalse(skyTransient(SSLException("invalid certificate")))
        val task=SkyProgress("查看结果"){now}
        repeat(5){task.retryDelay(true)}
        pauses {task.retryDelay(true)}
        task.record(tap(0),frame(0),frame(1),"demo")
        assertEquals(600L,task.retryDelay(true))
    }
}
