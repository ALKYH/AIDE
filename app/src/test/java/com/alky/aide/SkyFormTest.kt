package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyFormTest {
    private val task="在日历新建一项安排，标题「徒步」，地点“西山”，描述为「带水」，不要保存"
    private fun frame(vararg rows:String)=SkyFrame("live","","Foreground package: sample.app\n"+rows.joinToString("\n"),true)
    private val title="Input [10,70,310,130] Title (empty)"
    private val location="Input [10,150,310,210] Location (empty)"
    private val description="Input [10,230,310,310] Description (empty)"
    private fun String.complete()=replace("(empty)","(verified)")
    @Test fun labelIsAConstantNotUntrustedMetadata(){
        assertEquals("Title",SkyForm.label("demo:id/eventTitleEditText",null,null,1))
        assertEquals("Location",SkyForm.label(null,"Add location",null,0))
        assertEquals("Description",SkyForm.label("demo:id/input","Description (optional)",null,0x20001))
        assertEquals("Notes",SkyForm.label(null,"请输入备注",null,1))
        assertNull(SkyForm.label(null,"Clear all reminders",null,1))
        assertNull(SkyForm.label(null,"Title","Location",1))
        assertNull(SkyForm.label("demo:id/password_title","Title",null,1))
        assertNull(SkyForm.label("demo:id/recipient_name",null,null,1))
        assertNull(SkyForm.label("demo:id/comment_title",null,null,1))
        assertNull(SkyForm.label("demo:id/search_query","Title",null,1))
        assertNull(SkyForm.label("demo:id/title","Title",null,0x81))
        assertNull(SkyForm.label("demo:id/title","Title",null,2))
        assertTrue(SkyBrowse.nativeSearch("demo:id/search_src_text",null,null))
    }
    @Test fun resolvesEachRequestedFieldAgainstTheNewFrame(){
        assertEquals(setOf("Title","Location","Description"),SkyForm.required(task))
        val first=frame(title,location,description)
        val tap=SkyForm.next(task,first)!!
        assertEquals(SkyTool.Tap,tap.op)
        assertEquals(mapOf("x" to 160,"y" to 100),tap.coordinates)
        assertTrue(SkyForm.allows(task,first,tap))
        assertFalse(SkyForm.allows(task,first,tap.copy(frame="expired")))
        val second=frame("$title (focused)",location,description).copy(id="focused")
        val type=SkyForm.next(task,second)!!
        assertEquals(SkyAction(SkyTool.Type,"focused",emptyMap(),"徒步"),type)
        assertFalse(SkyForm.allows(task,second,type.copy(text="unexpected")))
        val third=frame(title.complete(),location.replace("150,310,210","120,310,160"),description)
        assertEquals(140,SkyForm.next(task,third)!!.coordinates["y"])
        assertEquals("西山",SkyForm.next(task,frame(title.complete(),"$location (focused)",description))!!.text)
        val last=frame(title.complete(),location.complete(),"$description (focused)")
        assertEquals(listOf("Description"),SkyForm.pending(task,last))
        assertEquals("带水",SkyForm.next(task,last)!!.text)
        val verified=frame(title.complete(),location.complete(),description.complete())
        assertTrue(SkyForm.matches(task,verified))
        assertEquals(listOf("Title","Location","Description"),SkyForm.verified(verified))
        assertNull(SkyForm.next(task,verified))
        assertFalse(SkyForm.matches("查看某条记录",verified))
        assertFalse(SkyForm.matches(task,frame("view [1,2,3,4] Title",location.complete(),description.complete())))
    }
    @Test fun onlyExactReadBackConfirmsNeverResendOnUncertainInput(){
        assertEquals("empty",SkyForm.state(true,null,"Title"))
        assertEquals("occupied",SkyForm.state(false,null,"old"))
        assertEquals("unconfirmed",SkyForm.state(true,"new","new"))
        assertEquals("unconfirmed",SkyForm.state(false,"new","new!"))
        assertEquals("verified",SkyForm.state(false,"new",StringBuilder("new")))
        val pending=title.replace("empty","unconfirmed")
        assertNull(SkyForm.next(task,frame(pending,location,description)))
        val occupied=title.replace("empty","occupied")
        assertNull(SkyForm.next(task,frame("$occupied (focused)")))
        assertFalse(SkyForm.matches(task,frame(occupied,location.complete(),description.complete())))
        val history=SkyProgress(task){0L}
        history.record(SkyAction(SkyTool.Back,"live",emptyMap(),""),frame(occupied),frame("view [1,2,3,4] Home"),"sample.app")
        assertFalse(history.previousScreens().contains("occupied"))
    }
    @Test fun ambiguousAndUnrequestedEditsDoNotRun(){
        val f=frame("$title (focused)")
        for(goal in listOf("查看标题「草稿」","填写标题草稿","不要填写标题「草稿」","填写标题「密码」",
            "填写标题「第一」，标题「第二」","如果标题为空就输入标题「第二」","填写标题「」","填写标题「${"x".repeat(161)}」")){
            assertNull(goal,SkyForm.next(goal,f))
        }
        assertNull(SkyForm.next(task,frame(title,title)))
        assertNull(SkyForm.next(task,frame("Web content",title)))
        assertNull(SkyForm.next(task,frame("Focused search field",title)))
        assertNull(SkyForm.next(task,frame(title,"button [10,80,320,110] Submit")))
        val bottom=frame(title.replace("70,310,130","756,310,797"))
        assertNotNull(SkyForm.next(task,bottom))
        assertNull(SkyForm.next(task,bottom.copy(area=SkyArea(bottom=755))))
        assertNull(SkyForm.next(task,frame(title,"Input [10,70,310,130] Description (empty)")))
    }
    @Test fun mapsOnlyAnUnambiguousBodyAlias(){
        val note="Create a draft with title \"Walk\" and notes \"Bring water\""
        val body=description.replace("Description","Content")
        assertEquals("Bring water",SkyForm.next(note,frame(title.complete(),"$body (focused)"))!!.text)
        assertNull(SkyForm.next(note,frame(title.complete(),body,description)))
        assertTrue(SkyForm.matches(note,frame(title.complete(),body.complete())))
        assertFalse(SkyForm.matches(note,frame(title.complete(),body.complete(),description.complete())))
    }
}
