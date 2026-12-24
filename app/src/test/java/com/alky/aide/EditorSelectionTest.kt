package com.alky.aide

import org.junit.Assert.assertEquals
import org.junit.Test

class EditorSelectionTest {
    @Test fun startsWithSelectedOccurrenceInsteadOfReplacingAnEarlierOne(){
        val text="abc\r\nabc abc"
        val query=selectedQuery(text,9..11)
        assertEquals("abc",query)
        val hits=findInText("file",text,query,1000)
        assertEquals(2,selectedMatch(text,9,hits))
        assertEquals(-1,selectedMatch(text,9,hits.take(1)))
    }

    @Test fun invalidOrMultilineSelectionDoesNotSeedSearch(){
        val text="one\ntwo"
        for(range in listOf(null,0..4,0..7,3..3,5..4,-1..2))assertEquals("",selectedQuery(text,range))
        assertEquals("",selectedQuery("a".repeat(257),0..256))
    }
}
