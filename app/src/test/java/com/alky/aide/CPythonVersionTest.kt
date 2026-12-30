package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class CPythonVersionTest {
    @Test fun runningAnExistingComponentAndInstallingAnApkHaveDifferentRequirements() {
        assertTrue(CPython.isSupported(1L, "3.13.16-1"))
        assertFalse(CPython.isCurrent(1L, "3.13.16-1"))
        assertTrue(CPython.isSupported(2L, "3.13.16-2"))
        assertFalse(CPython.isCurrent(2L, "3.13.16-2"))
        assertTrue(CPython.isSupported(3L, "3.13.16-3"))
        assertTrue(CPython.isCurrent(3L, "3.13.16-3"))
    }

    @Test fun mismatchedOrUnknownVersionsAreRejected() {
        val invalid = listOf(1L to "3.13.16-2", 2L to "3.13.16-1", 2L to null,
            2L to "3.13.16-3", 3L to "3.13.16-4", 3L to "3.13.16-2", 4L to "3.13.16-3")
        for ((code, name) in invalid) {
            assertFalse(CPython.isSupported(code, name))
            assertFalse(CPython.isCurrent(code, name))
        }
    }
}
