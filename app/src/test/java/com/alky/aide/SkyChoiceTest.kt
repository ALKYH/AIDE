package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyChoiceTest {
    private fun page(id:String,vararg lines:String)=SkyFrame(id,"","Foreground package: demo.editor\n"+lines.joinToString("\n"),true)
    private val goal="在日程中创建草稿，标题「展览」，忙闲状态设为「空闲」，不要保存"
    private fun form(id:String,value:String)=page(id,
        "Input [56,95,441,139] Title (empty)",
        "Spinner [50,690,446,712] Availability",
        "button [50,690,446,712] Show me as",
        "view [50,690,413,712] $value",
        "button [277,48,405,88] Done"
    )
    private fun menu(id:String,value:String="Available",role:String="view")=page(id,
        "Popup","$role [50,580,412,622] Busy (checked)",
        "$role [50,622,412,664] $value (unchecked)",
        "$role [50,664,412,706] Tentative (unchecked)"
    )
    @Test fun selectionIsVerifiedOnTheFormAndNeverReplayed(){
        for(role in listOf("view","button")){
            val choices=SkyChoice(goal)
            assertTrue(choices.required)
            val first=form("1","Busy")
            val open=choices.next(first)!!
            assertEquals(SkyAction(SkyTool.Tap,"1",mapOf("x" to 248,"y" to 701),""),open)
            assertFalse(choices.pending)
            choices.sent(open)
            assertTrue(choices.pending)
            assertNull(choices.next(first))
            assertNull(choices.next(form("lag","Busy")))
            val popup=menu("2",role=role)
            assertFalse(choices.matches(popup))
            val selected=choices.next(popup)!!
            assertEquals(SkyAction(SkyTool.Tap,"2",mapOf("x" to 231,"y" to 643),""),selected)
            choices.sent(selected)
            assertNull(choices.next(menu("3",role=role)))
            assertFalse(choices.matches(form("4","Busy")))
            assertNull(choices.next(form("5","Busy")))
            assertTrue(choices.matches(form("6","Available")))
            assertFalse(choices.pending)
            assertNull(choices.next(form("7","Available")))
            assertFalse(choices.matches(form("8","Tentative")))
        }
    }
    @Test fun aliasesAreScopedToAnExplicitRequestedField(){
        assertEquals("Availability",SkyChoice.field("demo:id/availability",null,"Show me as"))
        assertEquals("Priority",SkyChoice.field("demo:id/taskPrioritySpinner",null,null))
        assertEquals("Color",SkyChoice.field(null,"颜色",null))
        assertNull(SkyChoice.field("demo:id/password_spinner","Color",null))
        assertNull(SkyChoice.field(null,"Priority","Color"))
        for(text in listOf("新建日程，忙闲状态选「Free」","把可用性设为可用","Select Availability \"Free\"",
            "Set availability to free", "在「忙闲」下拉菜单中选择「空闲」")){
            val choice=SkyChoice(text)
            assertTrue(text,choice.required)
            assertTrue(text,choice.matches(form("read","Available")))
            assertFalse(text,choice.matches(form("read","Busy")))
        }
    }
    @Test fun rejectsUnrelatedSensitiveAndAmbiguousValues(){
        for(text in listOf("查看优先级「High」","不要把优先级设为「High」","如果是工作日，选择优先级「高」",
            "设置优先级「High」和优先级「Low」","设置优先级「提交」","选择可见性「Public」",
            "在列表中找出「Ready」并新建草稿，标题「优先级设为高」","新建日程草稿，标题「选择分类」，描述「用工作清单」")){
            assertFalse(text,SkyChoice(text).required)
        }
        val choice=SkyChoice(goal)
        val fields=form("a","Busy")
        assertNull(choice.next(fields.copy(controls=fields.controls+"\nWeb content")))
        assertNull(choice.next(fields.copy(controls=fields.controls+"\nbutton [50,690,446,712] Save")))
        assertNull(choice.next(fields.copy(controls=fields.controls+"\nbutton [50,80,190,145] Availability: Busy")))
        choice.sent(choice.next(fields)!!)
        val popup=menu("b")
        assertNull(choice.next(popup.copy(controls=popup.controls.replace("demo.editor","demo.other"))))
        assertNull(choice.next(popup.copy(controls=popup.controls+"\nbutton [20,90,440,130] Free")))
        assertNull(choice.next(menu("c","Available now")))
        assertNull(choice.next(popup.copy(controls=popup.controls+"\nbutton [20,600,470,665] Delete")))
    }
    @Test fun checkedRadioMayBeConfirmedOnlyInsideItsOwnDialog(){
        val c=SkyChoice("Select priority \"High\"")
        val row=page("1","button [10,230,450,290] Priority: Medium")
        c.sent(c.next(row)!!)
        val popup=page("2","Popup","view [10,100,250,140] Priority",
            "Radio [36,156,416,200]","button [36,156,416,200] High (unchecked)",
            "Radio [36,215,416,260]","button [36,215,416,260] Medium (checked)",
            "button [240,279,325,325] Cancel","button [332,279,424,325] OK")
        c.sent(c.next(popup)!!)
        val checked=popup.copy(id="3",controls=popup.controls.replace("High (unchecked)","High (checked)").replace("Medium (checked)","Medium (unchecked)"))
        assertFalse(c.matches(checked))
        assertNull(c.next(checked.copy(controls=checked.controls.replace("] OK","] Save"))))
        val ok=c.next(checked)!!
        assertEquals(378,ok.coordinates["x"])
        c.sent(ok)
        assertNull(c.next(checked.copy(id="4")))
        assertTrue(c.matches(page("5","button [10,212,450,264] Priority: High")))
    }
    @Test fun explicitLabelAndAdjacentSpinnerKeepTheChoicesSeparate(){
        val c=SkyChoice("新建任务草稿，优先级「高」，颜色选择「蓝色」")
        fun state(color:String)=page("x","view [16,120,157,161] Priority","Spinner [160,120,450,161]",
            "button [160,120,450,161] 高优先级","view [16,242,157,273] Color","Spinner [168,230,445,280]",
            "button [168,230,445,280] $color")
        assertFalse(c.matches(state("黄色")))
        assertEquals(255,c.next(state("黄色"))!!.coordinates["y"])
        assertTrue(c.matches(state("蓝色")))
    }
}
