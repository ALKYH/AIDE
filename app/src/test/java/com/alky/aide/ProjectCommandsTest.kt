package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class ProjectCommandsTest {
    @Test fun defaultAndUnknownModesUseSystemInstaller(){
        assertEquals(DeviceMode.STANDARD,DeviceMode.from(null))
        assertEquals(DeviceMode.STANDARD,DeviceMode.from("future-value"))
    }
    @Test fun installsStreamOnlyToCurrentProfile(){
        assertEquals(listOf("/system/bin/pm","install","-r","--user","10","-S","42"),
            ProjectCommands.install(42,ProjectCommands.androidUser(1010123)))
        assertThrows(IllegalArgumentException::class.java){ProjectCommands.install(0,0)}
    }
    @Test fun logSnapshotIsBoundedAndScopedToOneApplicationUid(){
        val args=ProjectCommands.logs(1012345,1010010)
        assertEquals(listOf("/system/bin/logcat","-b","main","-b","crash","--uid=1012345","-d","-v","brief"),args)
        val logs=(1..200).joinToString("\n"){"line "+it}
        val tail=ProjectCommands.logTail(logs.byteInputStream()).lines()
        assertEquals(120,tail.size);assertEquals("line 81",tail.first());assertEquals("line 200",tail.last())
        assertThrows(IllegalArgumentException::class.java){ProjectCommands.logs(12345,1010010)}
        assertThrows(IllegalArgumentException::class.java){ProjectCommands.logs(1000,10010)}
    }
}
