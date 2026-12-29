package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyRecoveryTest {
    private val app=SkyTarget("Notebook","reader.app",12344)
    private val other=SkyTarget("Planner","writer.app",12345)
    private val task="在 Planner 新建一条日程草稿，标题「展览」，地点「西馆」，描述「带水」，留在草稿，不要保存。"
    private val frame=SkyFrame("first","","""Foreground package: writer.app
Input [10,85,460,130] Title (verified)
Input [10,155,460,200] Location (verified)
Input [10,230,460,265] Description (verified) (focused)""",true)
    @Test fun rejectOutOfWindowProposalsBeforeCallingAndroid(){
        val area=SkyArea(0,23,480,776)
        val tap=SkyAction(SkyTool.Tap,"seen",mapOf("x" to 479,"y" to 775),"")
        assertTrue(tap.fits(area))
        assertFalse(tap.copy(coordinates=mapOf("x" to 0,"y" to 22)).fits(area))
        val swipe=tap.copy(op=SkyTool.Swipe,coordinates=tap.coordinates+mapOf("endX" to 0,"endY" to 23))
        assertTrue(swipe.fits(area))
        assertFalse(swipe.copy(coordinates=swipe.coordinates+("endY" to 776)).fits(area))
    }

    @Test fun recoverGeometryWithoutRetryingAnExplicitDenial(){
        val run=SkyProgress("读取标题"){0L}
        assertNull(run.verdict("""{"status":"blocked","reason":"目标被键盘遮挡"}""",frame))
        assertTrue(run.recheckDelay>0)
        assertThrows(SkyPause::class.java){
            run.verdict("""{"status":"blocked","reason":"用户拒绝了屏幕边缘操作"}""",frame)
        }
    }
    @Test fun noCompletionWhileAFieldOrAppIsStillMissing(){
        val run=SkyProgress(task){0L}
        val reply="""{"frame":"first","status":"done","evidence":"Title (verified)","result":"完成"}"""
        assertNull(run.verdict(reply,frame,listOf(app.pkg)))
        assertNull(run.verdict(reply,frame,fieldsReady=false))
        assertFalse(run.checking)
        assertNull(run.verdict(reply,frame))
        assertNotNull(run.verdict(reply.replace("first","second"),frame.copy(id="second")))
    }
    @Test fun localDraftDoesNotConsumeAdditionalInstructions(){
        assertTrue(SkyForm.justDraft(task,listOf(other.label)))
        assertFalse(SkyForm.justDraft(task+"顺便计算下周的天数",listOf(other.label)))
        assertFalse(SkyForm.justDraft(task.replace("日程","明天下午四点的日程"),listOf(other.label)))
        assertFalse(SkyForm.justDraft(task,listOf(app.label)))
        assertTrue(SkyForm.matches(task,frame))
        assertFalse(SkyForm.matches(task,frame.copy(controls=frame.controls.replace("Location (verified)","Location (occupied)"))))
    }
    @Test fun anImageCannotSupplyAnUnverifiedIntermediateValue(){
        val read=SkyVisualReading()
        val img=frame.copy(controls="Foreground package: reader.app",jpeg="image",controlsOnly=false,windowImage=true)
        val reply="""{"frame":"first","value":"28"}"""
        assertNull(read.read(app.pkg,reply,img))
        assertNull(read.read(app.pkg,reply,img))
        assertEquals("28",read.read(app.pkg,reply.replace("first","second"),img.copy(id="second")))
        assertFalse(read.pending(app.pkg))
        assertTrue(read.pending(other.pkg))
    }
    @Test fun aMatchingFormLabelCannotCertifyUnseenOrIncorrectReadings(){
        val run=SkyProgress("读取画布的手写整数和条目数字的总和，填写草稿"){0L}
        val img=frame.copy(controls="Foreground package: reader.app",jpeg="image",controlsOnly=false,windowImage=true)
        val read=run.reading
        assertTrue(read.needsNumber)
        assertFalse(read.consistent("36 + 5 = 41"))
        assertNull(read.read(app.pkg,"""{"frame":"first","value":36}""",img))
        assertNull(read.read(app.pkg,"""{"frame":"skip","value":""}""",img.copy(id="skip")))
        assertEquals("36",read.read(app.pkg,"""{"frame":"b","value":"36"}""",img.copy(id="b")))
        assertFalse(read.consistent("136 + 5 = 141"))
        assertFalse(read.consistent("36 + 5 = 42"))
        assertTrue(read.consistent("36 ＋ 5 ＝ 41。"))
        val reply="""{"frame":"first","status":"done","evidence":"Title","result":"23 + 5 = 28"}"""
        assertNull(run.verdict(reply,frame))
        assertNull(run.verdict(reply.replace("first","b"),frame.copy(id="b")))
        assertTrue(run.checking)
        assertNotNull(run.verdict(reply.replace("first","c").replace("23 + 5 = 28","36 + 5 = 41"),frame.copy(id="c")))
        assertFalse(SkyVisualReading("新建草稿，标题「手写数字」").needsNumber)
    }
    @Test fun exactMatchesSurviveAShortModelSummary(){
        val run=SkyProgress("在列表中找出完整名称"){0L}
        run.rememberListMatch(app.pkg,"Maple-09.txt")
        run.rememberListMatch(app.pkg,"[input]")
        val reply="""{"frame":"first","status":"done","evidence":"Title","result":"Maple"}"""
        assertNull(run.verdict(reply,frame))
        val result=run.verdict(reply.replace("first","next"),frame.copy(id="next"))!!
        assertTrue("Maple-09.txt" in result)
        assertFalse("[input]" in result)
        assertTrue(SkyDraft.requested(task))
        assertFalse(SkyDraft.requested("查看「草稿」"))
    }
    @Test fun crossAppAndDraftGoalsAreRoutedWithoutTreatingValuesAsCommands(){
        val apps=listOf(app,other)
        val goal="在 Notebook 找出「条目」，结合 Planner 里的记录进行汇总"
        assertEquals(apps,apps.requestedApps(goal))
        assertEquals(task,apps.naturalPhoneTask(task))
        assertEquals(listOf(other),apps.requestedApps(task.replace("展览","打开 Notebook")))
    }
}
