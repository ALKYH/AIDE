package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyBrowseTest {
    private fun frame(vararg lines:String)=SkyFrame("live","","Foreground package: demo.test\n"+lines.joinToString("\n"),true)
    @Test fun nativeSearchRequiresSemanticHintWithoutPrivateField(){
        assertTrue(SkyBrowse.nativeSearch("app:id/search_src_text",null,null))
        assertTrue(SkyBrowse.nativeSearch(null,"搜索条目",null))
        assertTrue(SkyBrowse.nativeSearch(null,null,"Find in library"))
        assertFalse(SkyBrowse.nativeSearch(null,null,"Enter a value"))
        assertFalse(SkyBrowse.nativeSearch("browser:id/url_bar","Search or type",null))
        assertFalse(SkyBrowse.nativeSearch("app:id/password_search","Search",null))
        assertTrue(SkyBrowse.readyForSearch(frame("Focused search field")))
        assertFalse(SkyBrowse.readyForSearch(frame("Focused search field","Occupied search field")))
        assertFalse(SkyBrowse.readyForSearch(frame("Focused editable field")))
        assertFalse(SkyBrowse.searchIntent("不要搜索这个名字"))
        assertNotNull(SkyPlan.navigationTap(frame("button [120,60,204,95] 搜索"),"Search"))
        assertNull(SkyPlan.navigationTap(frame("button [120,60,204,95] 搜索","button [220,60,320,95] Search"),"Search"))
    }
    @Test fun keepAllActualMatchingRows(){
        val screen=frame("EditText [1,1,2,2] Plum","view [10,80,220,133] Plum 3","view [10,160,220,180] Plum 9",
            "view [1,200,30,233] Plum 3","button [1,19,20,20] [input]")
        assertEquals(listOf("Plum 3","Plum 9"),SkyBrowse.matches(screen,"Plum"))
    }
    @Test fun listMovesRequireOneSafeViewport(){
        val region="Scrollable [10,79,468,653]"
        val f=frame(region)
        val next=SkyBrowse.scroll(f,"down")!!
        val prior=SkyBrowse.scroll(f,"up")!!
        assertEquals("live",next.getString("frame"))
        assertTrue(next.getInt("y")>next.getInt("endY"))
        assertEquals(prior.getInt("y"),next.getInt("endY"))
        assertNull(SkyBrowse.scroll(frame(region,"Scrollable [50,80,410,600]"),"up"))
        val full=frame("Scrollable [0,0,480,800]")
        assertNotNull(SkyBrowse.scroll(full,"up"))
        assertNull(SkyBrowse.scroll(full.copy(area=SkyArea(top=24)),"up"))
        assertNull(SkyBrowse.scroll(frame("view [10,90,135,220] Scrollable [10,79,468,653]"),"up"))
        assertNull(SkyBrowse.scroll(f,"sideways"))
    }
    @Test fun pickListOverShortHeaderAndRecognizeEnd(){
        val f=frame("Scrollable [5,70,475,165]#panel#down",
            "Scrollable [5,170,475,730]#list#up")
        val overlapped=frame("Scrollable [5,45,475,753]#panel#up","Scrollable [5,45,475,753]#list#down#up")
        assertNotNull(SkyBrowse.scroll(overlapped,"down"))
        assertFalse(SkyBrowse.atEnd(overlapped))
        assertTrue(SkyBrowse.atEnd(f))
        assertNull(SkyBrowse.scroll(f,"down"))
        val previous=SkyBrowse.scroll(f,"up")!!
        assertTrue(previous.getInt("y")>170)
        assertFalse(SkyBrowse.verticalSwipe(f,mapOf("x" to 20,"y" to 400,"endX" to 60,"endY" to 100)))
        assertTrue(SkyBrowse.verticalSwipe(f,mapOf("x" to 20,"y" to 400,"endX" to 60,"endY" to 610)))
        assertFalse(SkyBrowse.untilEnd("如果列表为空再滑到底"))
        assertTrue(SkyBrowse.untilEnd("请在应用列表里滚动到最后查看文件"))
    }
    @Test fun navigationIsNotAnArbitraryButton(){
        val row="tab [20,690,132,763] Library"
        val screen=frame(row)
        val task="查看收藏列表"
        assertTrue(SkyBrowse.navGroup("demo:id/navigation_bar","FrameLayout"))
        assertTrue(SkyBrowse.nativeTab("demo:id/tab_menu_library","FrameLayout",true,"Library"))
        assertFalse(SkyBrowse.nativeTab("demo:id/tab_menu_library","FrameLayout",false,"Library"))
        assertTrue(SkyBrowse.hitsTab(screen,task,66,720))
        assertFalse(SkyBrowse.hitsTab(screen,task,37,75))
        assertNull(SkyBrowse.tab(frame(row,row), "Library",task))
        assertNull(SkyBrowse.tab(frame(row.replace("tab ","button ")),"Library",task))
        assertNull(SkyBrowse.tab(frame(row.replace("tab ","activeTab ")),"Library",task))
        assertNull(SkyBrowse.tab(frame(row.replace("Library","Delete")),"Delete",task))
        assertNull(SkyBrowse.tab(frame("Web content",row),"Library",task))
        assertNull(SkyBrowse.tab(screen,"Library","不要切换"))
    }
    @Test fun chooseSourceBeforeReadingAndVerifyItsActivation(){
        val home=frame("activeTab [20,690,132,763] Home","tab [135,690,270,763] Library","view [12,144,201,203] Value 93")
        val sections=SkyBrowse.sections(home)!!
        val request=sections.request("查看资料库","reader.app",home.id)
        assertFalse(request.toString().contains("Value 93"))
        assertFalse(request.toString().contains("activeTab"))
        val wire=skyChatRequest("sample",request,setOf(SkyTool.Observe.wire))
        assertFalse(wire.has("tools"))
        assertFalse(wire.toString().contains("aideSectionOnly"))
        val response="""{"frame":"live","section":"Library"}"""
        assertEquals("Library",sections.choice(response,"live"))
        assertNull(sections.choice(response,"expired"))
        assertNull(sections.choice(response.replace("Library","Read"),"live"))
        val progress=SkyProgress("查看资料库"){0L}
        progress.expectSection("reader.app","Library")
        val reply="""{"status":"done","frame":"live","result":"93","evidence":"Value 93"}"""
        progress.checkSection("reader.app",home)
        assertNull(progress.verdict(reply,home))
        assertFalse(progress.checking)
        val library=home.copy(controls=home.controls.replace("activeTab ","tab ").replace("tab [135","activeTab [135"))
        progress.checkSection("reader.app",library)
        assertNull(progress.verdict(reply,library))
        assertTrue(progress.checking)
    }
    @Test fun nativeTabTriggersToolFreeCheckWithoutAPlan(){
        val progress=SkyProgress("查看收藏列表"){0L}
        val before=frame("tab [20,690,132,763] Library")
        val after=before.copy(id="next",controls=before.controls.replace("tab ","activeTab ")+"\nview [10,70,210,120] Album 25")
        progress.record(SkyAction(SkyTool.Tap,before.id,mapOf("x" to 66,"y" to 720),""),before,after,"demo.test")
        assertTrue(progress.inspectedTab)
        assertTrue(progress.reviewHistory(after).getJSONObject(0).getBoolean("aideReviewOnly"))
        val reply="""{"status":"done","frame":"next","result":"Album 25","evidence":"Album 25"}"""
        assertNull(progress.verdict(reply,after))
        assertNull(progress.verdict(reply,after.copy(id="later")))
        assertNotNull(progress.verdict(reply.replace("next","later"),after.copy(id="later")))
    }
    @Test fun repeatedSwitchesRequireNewWorkBeforeReopening(){
        val progress=SkyProgress("对比两份列表"){0L}
        val apps=listOf(SkyTarget("First","one.app",10567),SkyTarget("Second","two.app",10568))
        val before=frame("view [10,70,220,120] Item 10")
        val after=before.copy(id="next",controls="Foreground package: two.app\nview [10,70,210,160] Item 25")
        assertFalse(progress.covered(apps,"one.app"))
        val missing=progress.remaining(apps,"one.app")
        assertEquals(listOf("two.app"),missing)
        assertNull(progress.verdict("""{"status":"done","frame":"live","result":"10","evidence":"Item 10"}""",before,missing))
        assertFalse(progress.checking)
        progress.record(SkyAction(SkyTool.OpenApp,before.id,emptyMap(),"two.app"),before,after,"one.app")
        assertTrue(progress.covered(apps,"two.app"))
        assertTrue(progress.repeatedOpen("one.app","two.app"))
        assertTrue(progress.repeatedOpen("two.app","two.app"))
        assertFalse(progress.repeatedOpen("two.app","one.app"))
        progress.record(SkyAction(SkyTool.Swipe,after.id,emptyMap(),""),after,before,"two.app")
        assertFalse(progress.repeatedOpen("one.app","two.app"))
    }
    @Test fun planChecksActionScopeAndFreshFrame(){
        fun rows(op:String,value:String,task:String)=SkyPlan.prefix("""{"status":"plan","frame":"live","steps":[["$op","$value"]]}""",
            "live",task,"test",emptyList(),false,true)
        assertEquals(listOf(SkyStep("scroll","down")),rows("scroll","down","浏览列表"))
        assertEquals(listOf(SkyStep("tab","Notes")),rows("tab","Notes","查看资料"))
        assertNull(rows("scroll","up","不要滚动"))
        assertNull(rows("scroll","up","查看时间"))
        assertNull(rows("scroll","left","滚动"))
    }
}
