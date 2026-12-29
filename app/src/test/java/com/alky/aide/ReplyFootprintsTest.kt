package com.alky.aide

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyFootprintsTest {
    @Test fun requiresTheSameRowWidthAndFontAndAnIndependentSnapshot(){
        val cache=ReplyFootprints()
        val body="message"
        cache.remember(4,body,800,2f,1f,334)
        val copy=cache.snapshot()
        cache.remember(4,body,800,2f,1f,210)
        assertEquals(334,copy.height(4,body,800,2f,1f))
        assertEquals(0,copy.height(4,String(body.toCharArray()),800,2f,1f))
        assertEquals(0,copy.height(4,body,700,2f,1f))
        assertEquals(0,copy.height(4,body,800,3f,1f))
        assertEquals(0,copy.height(4,body,800,2f,1.2f))
        repeat(12){copy.remember(100+it,body,800,2f,1f,607)}
        assertEquals(0,copy.height(4,body,800,2f,1f))
        assertEquals(210,cache.height(4,body,800,2f,1f))
    }
}
