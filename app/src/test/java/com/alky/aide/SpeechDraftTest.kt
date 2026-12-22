package com.alky.aide

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class SpeechDraftTest {
    private fun dictate(text:String,result:String,selection:TextRange=TextRange(text.length),limit:Int=1200)=
        insertSpeech(TextFieldValue(text,selection),result,limit)

    @Test fun commandsKeepASeparator(){
        assertEquals("/device 打开日历",dictate("/device","打开日历")?.text)
        assertEquals("/review\n检查改动",dictate("/review\n","检查改动")?.text)
        assertEquals("/phone-use 点击",dictate("/phone-use "," 点击 ")?.text)
    }

    @Test fun replacesReversedSelectionAndMovesCaret(){
        val value=dictate("先启动再构建","测试",TextRange(3,1))!!
        assertEquals("先测试再构建",value.text)
        assertEquals(TextRange(3),value.selection)
    }

    @Test fun respectsCursorAndSpacing(){
        assertEquals("请查看日志",dictate("请日志","查看",TextRange(1))?.text)
        assertEquals("run unit tests",dictate("run tests","unit",TextRange(4))?.text)
        assertEquals("code review",dictate("code"," review ")?.text)
    }

    @Test fun blanksAndOverflowNeverCutOffExistingText(){
        assertNull(dictate("保留","   "))
        assertNull(dictate("已有文本","很长的描述",TextRange(1),5))
        assertEquals("修改文本",dictate("已有文本","修改",TextRange(0,2),4)?.text)
        assertNull(dictate("已有","😀",limit=3))
    }
}
