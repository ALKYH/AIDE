package com.alky.aide

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SkyPlanStreamTest {
    private val apps=listOf(SkyTarget("First","demo.first",10111),SkyTarget("Second","demo.second",10112))
    private val task="搜索中文，然后打开 Second 搜索中文"
    private val start="""{"status":"plan","frame":"live","steps":[["tap","Search"],"""
    private val typed=start+"""["type","中文"],"""
    private val body=typed+"""["see","中文"],["open","demo.second"],"""
    private val whole=body+"""["tap","Search"],["type","中文"],["see","中文"]]}"""
    private fun prefix(value:String,final:Boolean=false)=SkyPlan.prefix(value,"live",task,"demo.first",apps,false,final)
    private fun answer(value:String)=JSONObject().put("role","assistant").put("content",value)

    @Test fun partialRowsAreInertAndPrefixIsMonotonic(){
        val plan=prefix(whole,true)!!
        assertEquals(7,plan.size)
        for(i in 0..whole.length){
            val steps=prefix(whole.take(i))!!
            assertEquals(plan.take(steps.size),steps)
            assertNull(prefix(whole.take(i),true).takeIf {i<whole.length})
        }
        assertTrue(prefix(start.dropLast(1))!!.isEmpty())
        assertEquals(1,prefix(typed)!!.size)
        assertEquals(4,prefix(body)!!.size)
        assertNull(prefix(whole.replace("live","expired")))
        assertNull(prefix(whole.replace("demo.second","other.app")))
        assertNull(prefix(whole.replaceFirst("中文","private")))
        assertNull(prefix(whole.replaceFirst("see","tap")))
        assertNull(prefix(whole.replaceFirst("Search","Delete")))
        assertNull(prefix(whole+"{}",true))
        assertNull(prefix(" ".repeat(skyPlanLimit)+whole))
        assertNull(prefix(start+"""["tap","Search"],"""))
    }

    @Test fun webLinksNeedUserDirectionAndAnUnambiguousVisibleTarget(){
        val frame=SkyFrame("ticket","","link [22,61,78,87] 参观路线")
        val goal="点击「参观路线」，然后点击「地图」"
        val links="""{"status":"plan","frame":"ticket","steps":[["link","参观路线"],["link","地图"]]}"""
        assertEquals(2,SkyPlan.parse(links,frame,goal,"demo.first",apps,false)!!.size)
        assertTrue(SkyPlan.parse(links,frame,"查看路线","demo.first",apps,false)!!.isEmpty())
        assertEquals(50,SkyPlan.linkTap(frame,"参观路线",goal)!!.getInt("x"))
        assertNull(SkyPlan.linkTap(frame,"参观路线","只查看「参观路线」"))
        assertNull(SkyPlan.linkTap(frame,"参观路线","不要点击「参观路线」"))
        assertTrue(SkyPlan.namedLinks("如果方便，点击「参观路线」").isEmpty())
        assertTrue(SkyPlan.namedLinks("点击「登录」，点击「参观路线」").isEmpty())
        assertNull(SkyPlan.linkTap(frame.copy(controls=frame.controls+"\nlink [12,90,78,116] 参观路线"),"参观路线",goal))
        assertNull(SkyPlan.linkTap(frame.copy(controls=frame.controls.replace("link","button")),"参观路线",goal))
        for(label in listOf("Login","购买","删除","Download","Subscribe","Submit")){
            assertNull(SkyPlan.linkTap(frame.copy(controls=frame.controls.replace("参观路线",label)),label,"点击「$label」"))
        }
    }
    @Test fun optionalNavigationPrefixRequiresASingleExactMeaning(){
        val frame=SkyFrame("ticket","","button [1,1,30,30] Go to next month")
        assertEquals(15,SkyPlan.navigationTap(frame,"Next month")!!.getInt("x"))
        assertNull(SkyPlan.navigationTap(frame,"Next"))
        assertNull(SkyPlan.navigationTap(frame,"Previous month"))
        assertNull(SkyPlan.navigationTap(frame.copy(controls=frame.controls+"\nbutton [35,1,80,30] Next month"),"Next month"))
        assertNull(SkyPlan.navigationTap(frame.copy(controls=frame.controls.replace("Go to next month","Delete")),"Delete"))
        assertNull(prefix(start+"""["tap","Next month"],["tap","Go to next month"],"""))
    }
    @Test fun navigationCannotBeRepeatedByFallback(){
        val run=SkyProgress(task){0L}
        val before=SkyFrame("one","","Foreground package: demo.first\nbutton [2,2,45,32] Next\nTextView [2,42,150,62] A")
        val after=before.copy(id="two",controls=before.controls.replace("] A","] B"))
        val tap=SkyAction(SkyTool.Tap,"one",mapOf("x" to 20,"y" to 18),"")
        run.record(tap,before,after,"demo.first",planTap=true)
        assertThrows(SkyPause::class.java){run.before(tap.copy(frame="two"),after)}
        run.before(tap.copy(frame="two"),after.copy(controls=after.controls.replace("demo.first","demo.second")))
        assertTrue(run.previousScreens().contains("\"A\""))
    }

    @Test fun planOnlyUsesControlLabelsAndTaskScope(){
        val frame=SkyFrame("one","private-jpeg","Foreground package: demo.first\nbutton [1,2,3,4] Search\nTextView [1,2,3,4] unrelated")
        val req=skyPlanRequest(task,frame,apps)
        val body=skyChatRequest("test",req,SkyTool.entries.map {it.wire}.toSet()).toString()
        assertTrue("Search" in body && "demo.second" in body)
        for(term in listOf("private-jpeg","[1,2,3,4]","unrelated","aidePlanOnly","one at a time","tool_calls"))assertFalse(term,term in body)
    }

    @Test fun reviewUsesFreshFrameWithoutToolDefinitionsOrPreviousAnswer(){
        val frame=SkyFrame("new","/9j/"+"a".repeat(45),"TextView [1,2,3,4] result")
        val run=SkyProgress(task){0L}
        run.planned=true
        assertNull(run.verdict("""{"status":"done","frame":"old","result":"earlier-claim"}""",frame))
        val req=run.reviewHistory(frame)
        val body=skyChatRequest("test",req,SkyTool.entries.map {it.wire}.toSet())
        assertFalse(body.has("tools"))
        assertFalse(body.toString().contains("earlier-claim"))
        assertTrue(body.toString().contains("image_url"))
        assertNull(run.verdict("""{"status":"done","frame":"old","result":"bad","evidence":"result"}""",frame))
        assertNotNull(run.verdict("""{"status":"done","frame":"new","result":"ok","evidence":"result"}""",frame))
    }

    @Test fun networkFailureStopsQueuedRows()=runBlocking {
        val dispatched=mutableListOf<SkyStep>()
        val first=CompletableDeferred<Unit>()
        val failure=runCatching {
            withTimeout(2000){
                streamSkyPlan("live",task,"demo.first",apps,false,true,{publish->
                    publish(body)
                    first.await()
                    throw java.io.IOException()
                }){step->dispatched+=step;first.complete(Unit);delay(30);true}
            }
        }
        assertTrue(failure.exceptionOrNull() is java.io.IOException)
        assertEquals(1,dispatched.size)
    }

    @Test fun firstTapBeforeTailAndExactlyOnce()=runBlocking {
        val first=CompletableDeferred<Unit>()
        val actions=mutableListOf<SkyStep>()
        val ok=withTimeout(2000){
            streamSkyPlan("live",task,"demo.first",apps,false,true,{publish->
                publish(start)
                first.await()
                publish(start)
                publish(typed)
                publish(whole)
                answer(whole)
            }){step->actions+=step;first.complete(Unit);yield();true}
        }
        assertTrue(ok)
        assertEquals(prefix(whole,true),actions)
    }

    @Test fun rejectedActionCancelsProducerAndEditedOrCutTailNeverReplays()=runBlocking {
        for(mode in listOf("reject","edited","cut","buffered")){
            val first=CompletableDeferred<Unit>()
            val actions=mutableListOf<SkyStep>()
            val ok=withTimeout(2000){
                streamSkyPlan("live",task,"demo.first",apps,false,mode!="buffered",{publish->
                    publish(start)
                    if(mode!="buffered")first.await()
                    when(mode){
                        "reject"->awaitCancellation()
                        "edited"->answer(whole.replaceFirst("Search","Back"))
                        else->answer(typed)
                    }
                }){step->actions+=step;first.complete(Unit);mode!="reject"}
            }
            assertFalse(ok)
            assertEquals(if(mode=="buffered")0 else 1,actions.size)
        }
    }
}
