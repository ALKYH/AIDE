package com.alky.aide

import androidx.compose.ui.text.TextRange
import org.junit.Assert.*
import org.junit.Test

class EditorSessionsTest {
    @Test fun restoresOnlyMatchingFilesAndKeepsHistorySeparate(){
        val sessions=EditorSessions()
        val a=sessions.open("a.kt","a")
        a.edits.record("a","a1")
        a.text="a1"
        a.viewport.selection=TextRange(2,1)
        a.viewport.scrollY=235
        val b=sessions.open("b.kt","a1")
        assertFalse(b.edits.canUndo("a1"))
        val restored=sessions.open("a.kt","a1")
        assertEquals(TextRange(2,1),restored.viewport.selection)
        assertEquals(235,restored.viewport.scrollY)
        assertEquals("a",restored.edits.undo("a1"))
        restored.text="a"
        sessions.open("b.kt","a1")
        assertTrue(sessions.open("a.kt","a").edits.canRedo("a"))
        val changed=sessions.open("a.kt","external")
        assertEquals(TextRange.Zero,changed.viewport.selection)
        assertFalse(changed.edits.canRedo("a"))
    }

    @Test fun evictsOldestAndForgetsDirectoriesAtComponentBoundaries(){
        val cache=EditorSessions(maxFiles=2)
        val a=cache.open("src/A","")
        val b=cache.open("src2/B","")
        cache.open("src/A","")
        cache.open("C","")
        assertSame(a,cache.open("src/A",""))
        assertNotSame(b,cache.open("src2/B",""))
        val keep=cache.open("src2/B","")
        cache.forget("src")
        assertSame(keep,cache.open("src2/B",""))
        assertNotSame(a,cache.open("src/A",""))
    }

    @Test fun boundsInactiveHistoryEvenWhenSourceIsSmall(){
        val cache=EditorSessions(maxChars=5)
        val page=cache.open("a","a")
        page.edits.record("1234","a")
        cache.open("b","b")
        assertNotSame(page,cache.open("a","a"))
    }
}
