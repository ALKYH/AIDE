package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class ToolVersionsTest {
    @Test fun selectsStableVersionsInNumericOrder(){
        assertTrue(compareToolVersions("1.5.10","1.5.9")>0)
        assertTrue(compareToolVersions("3.0.12","3.1.1")<0)
        assertEquals(0,compareToolVersions("0.118.3","0.118.3"))
        assertThrows(IllegalArgumentException::class.java){compareToolVersions("0.119.0-beta.3","0.118.3")}
    }
}
