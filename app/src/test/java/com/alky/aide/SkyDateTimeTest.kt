package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyDateTimeTest {
    private fun frame(content:String,id:String="f")=SkyFrame(id,"","Foreground package: org.example\n"+content.trimIndent(),true)
    private fun tap(picker:SkyDateTime,frame:SkyFrame,x:Int,y:Int){
        val action=picker.next(frame)
        assertEquals(SkyAction(SkyTool.Tap,frame.id,mapOf("x" to x,"y" to y),""),action)
        picker.record(action!!,frame)
        assertNull(picker.next(frame.copy(id="fresh")))
    }
    private val form=frame("""
        button [90,110,260,162] Sat, Feb 24, 2024
        button [300,110,440,162] 10:10 AM
        button [300,500,430,550] Save
    """)
    private val goal="新建活动草稿，日期设为「2024年2月29日」，时间「下午3点半」，不要保存"
    @Test fun validAbsoluteAssignmentsOnly(){
        for(task in listOf(
            "选择 2025-02-29","选择 25:12","设置 8:99 pm","选择 2027-12-24 或 2027-12-28",
            "设置下午18:30","选择明天下午","请查看 2026-10-01 的日历","如何设置 2026-10-01",
            "新建草稿，标题「7:30 会议」","在日历草稿中不要选择 2027-10-01",
            "Set a title \"October 23, 2026\"","Choose 2026-10-02 and pay",
            "设置 10:30 和 13:00 中较合适的一项"
        ))assertNull(task,SkyDateTime.forTask(task))
        for(task in listOf(goal,"Set date to Feb 29, 2024 and time to 3:30 pm","Choose 2024-02-29 15:30")){
            val picker=checkNotNull(SkyDateTime.forTask(task))
            assertFalse(picker.matches(form))
            assertTrue(picker.matches(frame("button [40,130,250,180] 29 February 2024\nbutton [260,130,400,180] 15:30")))
        }
    }

    private val confirm="button [260,665,338,705] Cancel\nbutton [350,665,426,705] OK"
    private fun calendar(month:String,selected:Int)=frame(buildString {
        appendLine("button [50,190,100,226] Previous month")
        appendLine("button [380,190,430,226] Next month")
        for(i in 1..29){
            val x=55+(i-1)%7*50
            val y=240+(i-1)/7*50
            val box="[$x,$y,${x+48},${y+48}]"
            appendLine("button $box $i $month 2024")
            if(selected==i)appendLine("Selected $box")
        }
        append(confirm)
    })
    @Test fun navigateAcrossMonthsThenVerifyDayAndTimeOnForm(){
        val picker=SkyDateTime.forTask("选择 2024-02-29 15:30")!!
        tap(picker,form,175,136)
        val jan=calendar("January",29)
        assertTrue(picker.inPicker(jan))
        assertFalse(picker.matches(jan))
        tap(picker,jan,405,208)
        tap(picker,calendar("February",24),79,464)
        tap(picker,calendar("February",29),388,685)
        val withDate=form.copy(controls=form.controls.replace("Feb 24","Feb 29"))
        tap(picker,withDate,370,136)
        assertFalse(picker.matches(withDate))
        val after=withDate.copy(controls=withDate.controls.replace("10:10 AM","3:30 PM"))
        assertTrue(picker.matches(after))
        assertNull(picker.next(after))
    }

    private fun dial(am:Boolean,hour:Int,minute:Int,minutes:Boolean)=frame(buildString {
        appendLine("PickerPart [40,130,130,200] hours")
        appendLine("button [40,130,130,200] $hour")
        appendLine("PickerPart [150,130,240,200] minutes")
        appendLine("button [150,130,240,200] $minute")
        appendLine("button [280,130,340,160] AM")
        appendLine("button [280,170,340,200] PM")
        appendLine(if(am)"Selected [280,130,340,160]" else "Selected [280,170,340,200]")
        repeat(12){i->
            val x=60+i%4*80
            val y=270+i/4*80
            appendLine("button [$x,$y,${x+40},${y+40}] ${if(minutes)i*5 else i+1}")
        }
        append(confirm)
    })
    @Test fun switchPeriodAndDialWithoutGuessingCoordinates(){
        val picker=SkyDateTime.forTask(goal)!!
        tap(picker,dial(true,10,10,false),310,185)
        tap(picker,dial(false,10,10,false),240,290)
        tap(picker,dial(false,3,10,false),195,165)
        tap(picker,dial(false,3,10,true),240,370)
        tap(picker,dial(false,3,30,true),388,685)
        assertFalse(picker.matches(dial(false,3,30,true)))
        assertNull(SkyDateTime.forTask("选择下午3:31")!!.next(dial(false,3,30,true)))
    }
    @Test fun noSaveNoWrongPageNoBlindRetries(){
        val picker=SkyDateTime.forTask(goal)!!
        val selected=calendar("February",29)
        assertNull(picker.next(selected.copy(controls=selected.controls.replace(" OK"," Save"))))
        assertNull(picker.next(selected.copy(controls=selected.controls+"\nbutton [350,665,426,705] Submit")))
        assertNull(picker.next(form.copy(controls="Web content\n"+form.controls)))
        tap(picker,form,175,136)
        assertNull(picker.next(selected.copy(controls=selected.controls.replace("org.example","org.other"))))
        assertNull(picker.next(frame("button [100,250,250,290] Save")))
    }

    @Test fun independentRangeFieldsAndMaterialDateHeader(){
        val picker=SkyDateTime.forTask("新建日程，日期 2027-01-07，开始时间 13:15，结束时间 14:45")!!
        val edit=frame("""
            button [20,50,100,90] Cancel
            button [370,50,460,90] Done
            PickerPart [40,200,210,240] start_date
            button [40,200,210,240] Wed, Dec 23, 2026
            PickerPart [250,200,350,240] start_time
            button [250,200,350,240] 1:30 PM
            PickerPart [40,245,210,285] end_date
            button [40,245,210,285] Wed, Dec 23, 2026
            PickerPart [250,245,350,285] end_time
            button [250,245,350,285] 2:30 PM
        """)
        val popup=calendar("January",0).copy(controls=calendar("January",0).controls
            .replace(" January 2024","")+
            "\nbutton [150,190,259,226] January 2027"+
            "\nPickerPart [40,90,300,150] mtrl_picker_header_selection_text"+
            "\nview [40,90,300,150] Dec 23, 2026")
        assertFalse(picker.inPicker(edit))
        tap(picker,edit,125,220)
        tap(picker,popup,379,264)
        tap(picker,popup.copy(controls=popup.controls.replace("Dec 23, 2026","Jan 7, 2027")),388,685)
        val dated=edit.copy(controls=edit.controls.replace("Dec 23, 2026","Jan 7, 2027"))
        tap(picker,dated,300,220)
        tap(picker,dial(false,1,30,true),320,290)
        val start=dated.copy(controls=dated.controls.replace("1:30","1:15"))
        tap(picker,start,300,265)
        tap(picker,dial(false,2,30,true),160,450)
        val done=start.copy(controls=start.controls.replace("2:30","2:45"))
        assertTrue(picker.matches(done))
        assertNull(picker.next(done))
    }

    private val material="""
        PickerPart [260,665,338,705] material_timepicker_cancel_button
        PickerPart [350,665,426,705] material_timepicker_ok_button
    """.trimIndent()
    @Test fun nonDialMinuteUsesOnlyFocusedNumericMaterialInput(){
        val picker=SkyDateTime.forTask("设置时间 15:17")!!
        val clock=dial(false,3,10,true)
        val switch=clock.copy(controls=clock.controls+"\n"+material+
            "\nPickerPart [60,665,150,705] material_timepicker_mode_button"+
            "\nbutton [60,665,150,705] Switch to text input mode")
        tap(picker,switch,105,685)
        val keyboard=frame("""
            PickerPart [40,130,130,200] hour_input
            button [40,130,130,200] 03
            PickerPart [150,130,240,200] minute_input
            button [150,130,240,200] 10
            button [280,130,340,160] AM
            button [280,170,340,200] PM (checked)
        """.trimIndent()+"\n"+material+"\n"+confirm)
        tap(picker,keyboard,195,165)
        val focused=keyboard.copy(controls=keyboard.controls+
            "\nSelected [150,130,240,200]\nbutton [150,130,240,200] Minute 10 minutes (checked)")
        assertNull(picker.next(focused.copy(controls=focused.controls.replace("minute_input","secret"))))
        assertNull(picker.next(focused.copy(controls=focused.controls.replace("material_timepicker_ok_button","action_done"))))
        val input=picker.next(focused)
        assertEquals(SkyAction(SkyTool.Type,"f",emptyMap(),"17"),input)
        picker.record(input!!,focused)
        assertNull(picker.next(focused.copy(controls=focused.controls.replace("] 10","] 15"))))
        tap(picker,focused.copy(controls=focused.controls.replace("] 10","] 17")),388,685)
    }
}
