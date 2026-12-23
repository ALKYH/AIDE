package com.alky.aide

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SkyListScanTest {
    private val end="浏览列表直到最后"
    private fun page(vararg labels:String,bottom:Boolean=false,header:String=""):SkyFrame {
        val controls=buildString {
            appendLine("Foreground package: org.example.reader")
            appendLine("view [12,54,136,76] "+header)
            appendLine("Scrollable [5,90,475,680]#list"+if(bottom)"#up" else "#down#up")
            labels.forEachIndexed {i,label->
                val y=105+i*42
                appendLine("view [10,$y,400,"+(y+36)+"] "+label)
            }
        }
        return SkyFrame("page","",controls,true)
    }

    @Test fun boundedScanFindsMultipleTargetsAcrossOverlappingPages()=runBlocking {
        var n=0
        fun viewport()=page("Note $n","Note "+(n+1),header="Note 108")
        val scan=SkyListScan.forTask("在列表找到「Note 2」和“Note 108”，然后到其他应用查看「最近」",viewport())!!
        val saved=mutableListOf<String>()
        assertTrue(scan.run({viewport()},{n++;true},{error("distinct rows need no retry")},{saved+=it}))
        assertEquals(107,n)
        assertEquals(listOf("Note 2","Note 108"),saved)
    }
    @Test fun locateAnUnquotedIdentifierWithoutUsingAWebSearch()=runBlocking {
        var screen=page("Item-770")
        val scan=SkyListScan.forTask("在列表找到 Item-77 的属性",screen)!!
        val saved=mutableListOf<String>()
        assertTrue(scan.run({screen},{screen=page("Item-77: 15");true},{error("unexpected wait")},{saved+=it}))
        assertEquals(listOf("Item-77: 15"),saved)
    }
    @Test fun unquotedIdentifiersDoNotAbsorbSurroundingWords()=runBlocking {
        var screen=page("SKU-23")
        val scan=SkyListScan.forTask("找到编号为SKU-23和SKU-88的条目",screen)!!
        val saved=mutableListOf<String>()
        assertTrue(scan.run({screen},{screen=page("SKU-88");true},{fail()},{saved+=it}))
        assertEquals(listOf("SKU-23","SKU-88"),saved)
    }
    @Test fun waitForLazyPaginationAndConfirmBottom()=runBlocking {
        var screen=page("Entry 1")
        val scan=SkyListScan.forTask(end,screen)!!
        var steps=0
        var waits=0
        assertTrue(scan.run({screen},{
            screen=when(++steps){
                1->page("Entry 2",bottom=true)
                2->page("Entry 3","Loading...",bottom=true)
                else->error("overscrolled")
            }
            true
        },{
            screen=when(++waits){
                1->page("Entry 2","Entry 3")
                2,3->page("Entry 4",bottom=true)
                else->error("unbounded observation")
            }
        },{}))
        assertEquals(2,steps)
        assertEquals(3,waits)
    }
    @Test fun aDelayedListUpdateDoesNotReplayTheSwipe()=runBlocking {
        var screen=page("Entry 1")
        val scan=SkyListScan.forTarget("查找「编号」",screen,"编号")!!
        var steps=0
        var waits=0
        val saved=mutableListOf<String>()
        assertTrue(scan.run({screen},{steps++;false},{
            if(++waits==2)screen=page("编号 789")
        },{saved+=it}))
        assertEquals(1,steps)
        assertEquals(2,waits)
        assertEquals(listOf("编号 789"),saved)
    }
    @Test fun bouncingPagesAndChangingToolbarDoNotMeanProgress()=runBlocking {
        var screen=page("Alpha")
        val scan=SkyListScan.forTask(end,screen)!!
        var steps=0
        var waits=0
        assertFalse(scan.run({screen},{screen=page(if(++steps==1)"Beta" else "Alpha");true},{
            screen=page("Alpha",header="Ticker "+(++waits))
        },{}))
        assertEquals(2,steps)
        assertTrue(waits in 1..5)
    }
    @Test fun absentTargetAtConfirmedEndIsNotAHit()=runBlocking {
        var screen=page("A")
        val scan=SkyListScan.forTarget("在列表找到 xyz",screen,"xyz")!!
        assertFalse(scan.run({screen},{screen=page("B",bottom=true);true},{},{fail()}))
    }
    @Test fun rejectImplicitAndUnsafeScans(){
        val screen=page("Reference")
        fun extra(line:String)=screen.copy(controls=screen.controls+line)
        val task="在列表里查找「Reference」"
        assertNull(SkyListScan.forTask("如果列表为空才滑到底",screen))
        assertNull(SkyListScan.forTask("查看应用版本",screen))
        assertNull(SkyListScan.forTask(task,extra("Focused editable field")))
        assertNull(SkyListScan.forTask(task,extra("Web content")))
        assertNull(SkyListScan.forTask(task,extra("Scrollable [8,300,426,665]#list#down")))
        assertNull(SkyListScan.forTarget(task,screen,"hallucination"))
        assertNull(SkyListScan.forTask(task,extra("button [230,54,378,76] Search")))
        assertFalse(SkyBrowse.atEnd(screen.copy(controls=screen.controls.replace("#down#up",""))))
    }
    @Test fun aScreenOrEditorChangeStopsLocalScrolling()=runBlocking {
        val initial=page("First")
        val scan=SkyListScan.forTask(end,initial)!!
        for(controls in listOf(
            initial.controls.replace("org.example.reader","unrelated.app"),
            initial.controls.replace("5,90,475,680","15,90,397,238"),
            initial.controls+"Focused search field",
            initial.controls+"Web content"
        )){
            var screen=initial
            var steps=0
            assertFalse(scan.run({screen},{steps++;screen=initial.copy(controls=controls);true},{fail()},{}))
            assertEquals(1,steps)
        }
    }
    @Test fun endlessFeedsReturnControlToThePlanner()=runBlocking {
        var steps=0
        val scan=SkyListScan.forTask(end,page("Row 0"))!!
        assertFalse(scan.run({page("Row $steps")},{steps++;check(steps<=256);true},{fail()},{}))
        assertEquals(256,steps)
    }
}
