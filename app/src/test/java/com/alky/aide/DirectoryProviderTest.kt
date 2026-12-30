package com.alky.aide

import com.alky.aide.engine.WorkEntry

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DirectoryProviderTest {
    @Test fun privilegedListingRemainsOnlyMetadata() {
        val page=DirectoryPage.parse("/system","bin/\nfile name\n../\n.\n/subdir/\n\u0001ignored\n"+DirectoryPage.truncation)
        assertTrue(page.truncated)
        assertEquals(listOf(WorkEntry("/system/bin",true,-1,0),WorkEntry("/system/file name",false,-1,0)),page.entries)
        assertEquals("bin/\nfile name\n"+DirectoryPage.truncation,page.display())
        assertFalse(DirectoryPage.parse("/","ambiguous/\nambiguous").entries.single().directory)
    }

    @Test fun rechecksGrantAcrossTransport()=runBlocking {
        var granted=true
        var calls=0
        val provider=DeviceDirectoryProvider({check(granted)}) {calls++;granted=false;"bin/"}
        assertTrue(runCatching {provider.list("/system")}.isFailure)
        assertTrue(runCatching {provider.list("/system")}.isFailure)
        granted=true
        assertTrue(runCatching {provider.list("/../system")}.isFailure)
        assertEquals(1,calls)
    }
}
