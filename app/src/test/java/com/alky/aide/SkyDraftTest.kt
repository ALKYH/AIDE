package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyDraftTest {
    private val goal="新建一条日程草稿，标题「公园野餐」，地点「东门」，描述「带水」"
    private val opener="button [390,705,440,760] New Event"
    private val first="button [286,616,330,652] Task"
    private val second="button [286,708,330,744] Event"
    private fun frame(vararg lines:String)=SkyFrame("visit","","Foreground package: sample.test\n"+lines.joinToString("\n"),true)

    @Test fun preferThePopupChoiceOverTheLingeringOpener(){
        val grid=arrayOf("button [5,42,475,780] ","button [260,672,334,770] Wednesday","button [334,672,450,770] Thursday")
        assertEquals(SkyAction(SkyTool.Tap,"visit",mapOf("x" to 415,"y" to 732),""),
            SkyDraft.open(goal,frame(*grid,opener)))
        val menu=frame(*grid,first,second,opener).copy(id="expanded")
        assertEquals(SkyAction(SkyTool.Tap,"expanded",mapOf("x" to 308,"y" to 726),""),SkyDraft.open(goal,menu))
        assertNull(SkyDraft.open(goal,frame(opener,first,second,"Input [12,98,310,158] Title (empty)")))
    }
    @Test fun requireUniqueNonSensitiveNativeDestination(){
        assertNotNull(SkyDraft.open(goal,frame("button [20,10,100,50] New Event")))
        for(page in listOf(frame(opener,opener),frame(first,second),frame(second,opener),
            frame(first,second,second,opener),frame(opener,first,second,"button [10,50,460,766] "),
            frame("button [10,50,460,766] Submit",opener),frame("Web content",opener),
            frame("button [100,170,180,210] Save Event"),frame("button [20,10,100,50] New Event").copy(area=SkyArea(top=40)),
            frame(opener,"Focused editable field"),frame("button [100,110,250,140] New Event and publish"))){
            assertNull(page.controls,SkyDraft.open(goal,page))
        }
    }
    @Test fun requireExplicitDraftAndLiteralAssignments(){
        for(instruction in listOf("查看已创建的日程草稿，标题「会议」","不要新建日程草稿，标题「会议」",
            "新建日程草稿","新建日程，标题「会议」","新建任务草稿，标题「日程」",
            "如果需要可新建日程草稿，标题「会议」","新建事件和任务草稿，标题「会议」")){
            assertNull(instruction,SkyDraft.open(instruction,frame(opener)))
        }
        assertNotNull(SkyDraft.open("创建日程草稿并填写标题「事项」",frame(opener)))
        assertNotNull(SkyDraft.open("新建日程草稿，标题「事项」，完成后汇报任务结果",frame(opener)))
        assertNotNull(SkyDraft.open("Create a draft note with title \"Trip\"",frame("button [110,110,250,165] 添加笔记")))
    }
}
