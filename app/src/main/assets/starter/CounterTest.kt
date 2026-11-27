package dev.local.preview

import org.junit.Assert.assertEquals
import org.junit.Test

class CounterTest {
    @Test fun incrementContinuesFromSavedValue() {
        val counter = Counter(4)
        assertEquals(5, counter.increment())
        assertEquals(5, counter.value)
    }
}
