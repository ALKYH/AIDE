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
    @Test fun localKeypadMustBeReadBackBeforeCompletion(){
        val task=SkyProgress("读取数值"){now}
        task.keypadSent=true
        assertFalse(task.keypadComplete)
        task.keypadCompleted("23+8=")
        val view=frame(1).copy(controls="view [1,2,40,20] 31",controlsOnly=true)
        assertTrue(task.reviewHistory(view).getJSONObject(1).toString().contains("23+8="))
        assertNull(task.verdict(done(1,"31"),view))
        assertNull(task.verdict(done(1,"32"),view))
        assertNotNull(task.verdict(done(1,"31"),view))
    }
    @Test fun numericEvidenceStillRequiresExactNewLabel(){
        val task=SkyProgress("读取数值"){now}
        val view=frame(1).copy(controls="view [1,2,40,20] 503\nbutton [1,30,60,70] 5",controlsOnly=true)
        val answer=JSONObject(done(1)).put("evidence",503).toString()
        assertNull(task.verdict(answer,view))
        val review=task.reviewHistory(view)
        assertFalse(review.getJSONObject(0).toString().contains("503"))
        assertTrue(review.getJSONObject(1).toString().contains("503"))
        assertNull(task.verdict(answer,view.copy(id="new")))
        assertNull(task.verdict(answer,view.copy(controls="view [1,2,40,20] 1503")))
        assertNotNull(task.verdict(answer,view))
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
    @Test fun delayedEffectReplacesTicketAndStopsReadingOnChange()=kotlinx.coroutines.runBlocking {
        var reads=0
        val waits=mutableListOf<Long>()
        val changed=observeSkyEffect(frame(0),{waits+=it}){
            reads++
            frame(if(reads>=3)1 else 0).copy(id="read$reads")
        }
        assertEquals("read3",changed.id)
        assertEquals(listOf(120L,320L),waits)
        val same=observeSkyEffect(frame(0),{}){frame(0).copy(id="read${++reads}")}
        assertEquals("read7",same.id)
        assertThrows(SkyPause::class.java){kotlinx.coroutines.runBlocking {
            observeSkyEffect(frame(0),{throw SkyPause("权限已变更")}){frame(0)}
        }}
        Unit
    }
    @Test fun webNavigationIgnoresToolbarAndRemembersDetailBeforeReturning()=kotlinx.coroutines.runBlocking {
        val detail=SkyFrame("detail","","Foreground package: demo\nbutton [1,2,4,5] Tab\nWeb content\nview [1,61,45,80] East 36\nlink [1,90,59,110] Index")
        val loading=detail.copy(id="loading",controls=detail.controls.replace("Tab","Loading"))
        val index=detail.copy(id="index",controls=detail.controls.replace("East 36","Today"))
        val pages=listOf(loading,index).iterator()
        val result=observeSkyEffect(detail,{}){pages.next()}
        assertEquals(index,result)
        val task=SkyProgress("点击「Index」"){now}
        task.record(tap(0).copy(coordinates=mapOf("x" to 30,"y" to 100)),detail,index,"demo",true)
        assertTrue(task.linksComplete)
        val history=task.reviewHistory(index).toString()
        assertTrue("East 36" in history)
        assertTrue("linksAlreadyTappedInOrder" in history)
        assertFalse("Loading" in history)
    }
    @Test fun labelInIndexIsNotProofOfFinalWebNavigation(){
        val task="打开浏览器，在当前网页点击「First」，再点击「Last」"
        val run=SkyProgress(task){now}
        val frame=SkyFrame("one","","Foreground package: demo\nWeb content\nlink [3,55,57,89] First\nlink [3,100,57,150] Last")
        val page=frame.copy(id="two",controls=frame.controls.replace("First","Details"))
        val claim="""{"status":"done","frame":"two","result":"ok","evidence":"Last"}"""
        assertEquals(2,SkyPlan.webSteps(frame,task)!!.size)
        assertNull(SkyPlan.webSteps(frame,"如果有结果，"+task))
        run.record(tap(0).copy(coordinates=mapOf("x" to 32,"y" to 70)),frame,page,"demo",true)
        assertEquals("Last",run.nextLink)
        repeat(2){assertNull(run.verdict(claim,page))}
        assertFalse(run.linksComplete)
        val end=page.copy(id="three",controls=page.controls.replace("Details","Done"))
        run.record(tap(1).copy(coordinates=mapOf("x" to 35,"y" to 120)),page,end,"demo",true)
        assertTrue(run.linksComplete)
        assertNull(run.verdict(claim,page))
        assertNotNull(run.verdict(claim.replace("two","three"),end))
    }
    @Test fun temporaryBlockReplansWithoutAcceptingOrReplayingAnAction(){
        val task=SkyProgress("查看结果"){now}
        val waiting="""{"status":"blocked","reason":"页面加载中，暂时未找到结果"}"""
        assertNull(task.verdict(done(1),frame(1)))
        for(wait in listOf(250L,500L,1000L)){
            assertNull(task.verdict(waiting,frame(1)))
            assertFalse(task.checking)
            assertEquals(wait,task.recheckDelay)
        }
        pauses {task.verdict(waiting,frame(1))}
        task.record(tap(1),frame(1),frame(2),"demo")
        assertEquals(0L,task.recheckDelay)
        assertNull(task.verdict(waiting,frame(2)))
        assertNull(task.verdict(done(2),frame(2)))
        assertNotNull(task.verdict(done(2),frame(2)))
        for(reason in listOf("等待人工确认，页面加载中","未找到权限","验证码未显示","permission denied, not visible")){
            pauses {task.verdict("""{"status":"blocked","reason":"$reason"}""",frame(2))}
        }
    }
    @Test fun displaySpacesDoNotChangeEvidenceValues(){
        val task=SkyProgress("查看结果"){now}
        assertNull(task.verdict(done(1),frame(1)))
        assertNull(task.verdict(done(1,"Count = 11"),frame(1)))
        assertNotNull(task.verdict(done(1,"Count\u00a0=  1"),frame(1)))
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
