package com.alky.aide

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SkyEvidenceTest {
    private fun page(vararg labels:String,web:Boolean=false):SkyFrame {
        val controls=buildString {
            appendLine("Foreground package: demo.app")
            appendLine("button [1,2,3,4] Sticky toolbar")
            if(web)appendLine("Web content")
            labels.forEach {appendLine("view [1,2,3,4] "+it)}
        }
        return SkyFrame("ticket","private image",controls)
    }
    private fun SkyProgress.leave(op:SkyTool,before:SkyFrame,after:SkyFrame,pkg:String="demo.app"){
        val point=if(op==SkyTool.Tap)mapOf("x" to 11,"y" to 31) else emptyMap()
        record(SkyAction(op,before.id,point,""),before,after,pkg)
    }
    private fun SkyProgress.saved()=JSONObject(previousScreens().substringAfter(": "))

    @Test fun preserveIntermediatePagesWithoutStickyChrome(){
        val run=SkyProgress("比较不同页面"){0L}
        val list=page("Entry A","Entry B")
        val scrolled=page("Entry B","Entry C")
        val detail=page("Value 42")
        run.leave(SkyTool.Swipe,list,scrolled)
        assertFalse("Entry B" in run.previousScreens())
        run.leave(SkyTool.Tap,scrolled,detail)
        run.leave(SkyTool.Back,detail,scrolled)
        val previous=run.previousScreens()
        for(label in listOf("Entry A","Entry B","Entry C","Value 42")){
            assertTrue(label in previous)
            assertFalse(label in run.instructions())
        }
        assertFalse("Sticky toolbar" in previous)
        assertEquals("Value 42",run.saved().getJSONArray("demo.app").getString(0))
    }

    @Test fun boundedHistoryPrefersExplicitEvidenceAndRecentVisits(){
        val run=SkyProgress("多页浏览"){0L}
        run.remember("demo.app","已核验条目")
        repeat(45){i->
            run.leave(SkyTool.Swipe,page("记录 #$i","记录   #$i","已核验条目"),page("其他内容"))
        }
        val entries=run.saved().getJSONArray("demo.app")
        assertTrue(entries.length()<=22)
        assertEquals("已核验条目",entries.getString(0))
        assertEquals("记录 #44",entries.getString(1))
        assertEquals("记录 #43",entries.getString(2))
        assertFalse("记录 #0" in run.previousScreens())
        repeat(6){i->run.leave(SkyTool.OpenApp,page("value $i"),page("next"),"app.$i")}
        val groups=run.saved()
        assertEquals(4,groups.length())
        assertTrue(groups.has("demo.app"))
        assertTrue(groups.has("app.5"))
        assertFalse(groups.has("app.0"))
    }

    @Test fun fieldsSecretsAndControlMetadataStayOutOfHistoricalContext(){
        val run=SkyProgress("回到上一页"){0L}
        val before=page("正文","[input]","验证码 1357","Password: secret").let {
            it.copy(controls=it.controls+"EditText [1,2,3,4] draft\nAutoCompleteTextView [1,2,3,4] query\n")
        }
        run.remember("demo.app","Bearer abcdefgh")
        run.leave(SkyTool.Back,before,page("首页"))
        val history=run.previousScreens()
        assertTrue("正文" in history)
        for(excluded in listOf("draft","query","1,2,3,4","[input]","1357","secret","ticket","abcdefgh","private image"))
            assertFalse(excluded,excluded in history)
    }

    @Test fun webScrollingRemembersOnlyDepartedWebsiteLabels(){
        val run=SkyProgress("滚动阅读网页"){0L}
        repeat(5){i->
            run.leave(SkyTool.Swipe,page("Page $i","Site bar",web=true),page("Page "+(i+1),"Site bar",web=true))
        }
        val pages=run.saved().getJSONArray("earlierWebPages")
        assertEquals(3,pages.length())
        assertEquals("Page 4",pages.getJSONArray(2).getString(0))
        for(excluded in listOf("Page 0","Site bar","Sticky toolbar"))assertFalse(excluded in run.previousScreens())
    }
}
