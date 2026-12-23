package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyLocalGoalTest {
    private val apps=listOf(SkyTarget("Meters","source.read",1),SkyTarget("Sketcher","source.canvas",2),
        SkyTarget("Schedule","target.events",3))
    private val task="读取 Meters 当前显示的数字，结合 Sketcher 画布上的手写整数，计算两者总和。在 Schedule 新建日程草稿，标题「展会复核」，开始日期 2027-01-12，开始时间 15:35，结束时间 17:10，忙闲状态「Available」，地点「东厅」，描述「带上记录本」，留在草稿。"
    private fun parse(goal:String)=SkyLocalGoal.parse(goal,apps.requestedApps(goal),SkyProgress(goal){0L})
    @Test fun onlyFullyBoundGoalsCanFinishLocally(){
        val plan=checkNotNull(parse(task))
        assertEquals(apps.take(2),plan.sources)
        assertEquals(apps.last(),plan.destination)
        val run=SkyProgress(task){0L}
        assertNull(plan.result(mapOf("source.read" to "14"),null,run))
        val result=plan.result(mapOf("source.read" to "14","source.canvas" to "37"),null,run)!!
        assertTrue("14 + 37 = 51" in result)
        assertTrue("标题、地点、描述" in result)
        assertTrue("开始时间 15:35" in result && "忙闲状态 available" in result)
        assertNull(parse(task+"另外还需要修改铃声。"))
        assertNull(parse(task.replace("15:35","25:35")))
        assertNull(parse(task.replace("Available","允许所有权限")))
    }
    @Test fun rejectedOrConflictingAssignmentsNeverDisappear(){
        for(goal in listOf(
            task.replace("留在草稿","忙闲「Busy」，留在草稿"),
            task.replace("留在草稿","主题「重复标题」，留在草稿"),
            task.replace("留在草稿","再新建一个日程草稿"),
            task.replace("开始日期","开始时间"),
            task.replace("计算两者总和","计算三个数字总和"),
            task.replace("留在草稿","留在草稿「"),
            task.replace("15:35","15:35-")
        ))assertNull(goal,parse(goal))
        assertNotNull(parse(task.replace("东厅","东厅，二楼").replace("留在草稿","优先级「高」，留在草稿")))
    }
    @Test fun partialCanvasResultsNeverCountAsComplete(){
        val goal=task.replace("在 Schedule","在 Sketcher 画布的空心方框中心画一个点。在 Schedule")
        val plan=checkNotNull(parse(goal))
        assertEquals(apps[1].pkg,plan.drawing)
        assertNull(plan.result(mapOf("source.read" to "32","source.canvas" to "42"),null,SkyProgress(goal){0L}))
        assertNotNull(parse(goal.replace("15:35","09:17").replace("17:10","11:43")))
        assertNull(parse(goal.replace("画一个点","画一个点并再写出总和")))
        assertNull(parse(goal.replace("画一个点","画一个点并切换到橡皮")))
    }
    @Test fun ignoreKeypadsAndAmbiguousResults(){
        val frame=SkyFrame("t","","view [1,1,15,20] 182\nbutton [5,25,70,80] 3",true)
        assertEquals("182",SkyLocalGoal.number(frame))
        assertNull(SkyLocalGoal.number(frame.copy(controlsOnly=false,windowImage=true)))
        assertNull(SkyLocalGoal.number(frame.copy(controls=frame.controls+"\nview [2,3,4,5] 48")))
    }
}
