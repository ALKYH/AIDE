package com.alky.aide

import org.junit.Assert.assertEquals
import org.junit.Test

class EditorIndentTest {
    @Test fun aCaretStillInsertsSpacesInPlace() {
        assertEquals(IndentedText("a    b",5,5),indentText("ab",1,1,4))
        assertEquals(IndentedText("  ",2,2),indentText("",0,0,2))
        assertEquals(IndentedText("a\n  ",4,4),indentText("a\n",2,2,2))
    }

    @Test fun aPartialSelectionMovesTheWholeLineWithoutChangingSelectedCode() {
        val input="前\nval 总数 = 5"
        val result=indentText(input,6,8,4)
        assertEquals(IndentedText("前\n    val 总数 = 5",10,12),result)
        assertEquals("总数",result.text.substring(result.start,result.end))
        assertEquals(IndentedText(input,6,8),indentText(result.text,10,12,4,outdent=true))
    }

    @Test fun fullSelectionIsSafeInBothDirectionsWithBlankLinesAndCrLf() {
        val input="one\r\n\r\ntwo\r\n"
        val expected="    one\r\n\r\n    two\r\n"
        assertEquals(IndentedText(expected,0,expected.length),indentText(input,0,input.length,4))
        val backward=indentText(input,input.length,0,4)
        assertEquals(IndentedText(expected,expected.length,0),backward)
        assertEquals(IndentedText(input,input.length,0),
            indentText(backward.text,backward.start,backward.end,4,outdent=true))
    }

    @Test fun aSelectionEndingAtTheNextLineStartExcludesThatLine() {
        val text="a\nb\nc"
        assertEquals(IndentedText("a\n  b\nc",2,6),indentText(text,2,4,2))
        assertEquals(IndentedText("  a\n  b\nc",8,0),indentText(text,4,0,2))
        assertEquals(IndentedText("a\n\nb",2,3),indentText("a\n\nb",2,3,4))
    }

    @Test fun outdentRemovesOneIndentLevelAndClampsOffsetsInsideIt() {
        val text="\tx\n  \ty\n      z"
        assertEquals(IndentedText("x\ny\n  z",0,7),indentText(text,0,text.length,4,outdent=true))
        assertEquals(IndentedText("x\ny",2,2),indentText("x\n    y",4,4,4,outdent=true))
        assertEquals(IndentedText("x\ny",2,0),indentText("  x\n  y",5,1,4,outdent=true))
        assertEquals(IndentedText("a\n",2,2),indentText("a\n",2,2,4,outdent=true))
        assertEquals(IndentedText("",0,0),indentText("",0,0,4,outdent=true))
    }
}
