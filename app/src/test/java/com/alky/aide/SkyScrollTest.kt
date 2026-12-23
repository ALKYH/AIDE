package com.alky.aide

import com.alky.aide.SkyScroll.Choice
import com.alky.aide.SkyScroll.Move.*
import com.alky.aide.SkyScroll.Target
import org.junit.Assert.*
import org.junit.Test

class SkyScrollTest {
    @Test fun scrollWaitIsBoundedAndObservesLateMovement(){
        assertEquals(205L,SkyScroll.waitMillis(150,null))
        assertEquals(0L,SkyScroll.waitMillis(360,null))
        assertEquals(205L,SkyScroll.waitMillis(150,105))
        assertEquals(55L,SkyScroll.waitMillis(310,20))
        assertEquals(0L,SkyScroll.waitMillis(380,80))
        assertEquals(0L,SkyScroll.waitMillis(650,0))
    }
    @Test fun onlySmallVerticalRowDriftInsideTheSameListCanSettle(){
        val first="Scrollable [8,99,470,622]#list#down\nview [41,160,440,200] Row 3"
        fun accepts(next:String)=SkyScroll.settling(first,next,120,200)
        assertTrue(accepts(first.replace("160,440,200","162,440,202")))
        assertFalse(accepts(first.replace("160,440,200","175,440,215")))
        assertFalse(accepts(first.replace("Row 3","Row 4")))
        assertFalse(accepts(first.replace("down","up")))
        assertFalse(accepts(first.replace("view","button")))
    }
    private val generic=setOf(Forward,Backward)

    @Test fun standardListsSupportBothGenericDirections(){
        for(moves in listOf(
            SkyScroll.moves("android.widget.ScrollView",null,null,1080,620,generic),
            SkyScroll.moves("androidx.recyclerview.widget.RecyclerView",null,null,1080,1660,generic),
            SkyScroll.moves("android.view.View",-1,1,1080,500,generic),
            SkyScroll.moves("android.view.View",120,3,1080,1960,generic)
        )){
            assertTrue(SkyScroll.vertical(moves))
            val hits=listOf(Target(-1,moves))
            assertEquals(Choice(0,Forward),SkyScroll.choose(hits,10,-300))
            assertEquals(Choice(0,Backward),SkyScroll.choose(hits,-10,300))
            assertNull(SkyScroll.choose(hits,300,10))
        }
    }
    @Test fun genericActionsNeverOverrideAdvertisedDirections(){
        val moves=SkyScroll.moves("RecyclerView",30,1,600,1200,generic+Down)
        val hits=listOf(Target(-1,moves))
        assertEquals(Choice(0,Down),SkyScroll.choose(hits,0,-400))
        assertNull(SkyScroll.choose(hits,0,400))
        val horizontal=SkyScroll.moves("RecyclerView",1,30,960,320,generic+Right)
        assertFalse(SkyScroll.vertical(horizontal))
        assertNull(SkyScroll.choose(listOf(Target(-1,horizontal)),0,-100))
    }
    @Test fun nearestNestedContainerHandlesOnlyItsSupportedDirection(){
        val hits=listOf(Target(-1,setOf(Down,Up)),Target(0,setOf(Forward)),Target(1,setOf(Left,Right)))
        assertEquals(Choice(1,Forward),SkyScroll.choose(hits,0,-350))
        assertEquals(Choice(0,Up),SkyScroll.choose(hits,0,350))
        assertEquals(Choice(2,Right),SkyScroll.choose(hits,-300,20))
        assertEquals(Choice(2,Left),SkyScroll.choose(hits,300,20))
    }
    @Test fun ambiguousHitsAndGesturesDoNotProduceActions(){
        val root=Target(-1,generic)
        val child=Target(0,generic)
        assertNull(SkyScroll.choose(listOf(root,root),0,-200))
        assertNull(SkyScroll.choose(listOf(root,child,child),0,-200))
        assertNull(SkyScroll.choose(listOf(root),200,-200))
        assertNull(SkyScroll.choose(emptyList(),0,-200))
        assertNull(SkyScroll.choose(listOf(Target(-1,setOf(Backward))),0,-200))
    }
    @Test fun unknownAndHorizontalWidgetsCannotBecomeGenericVerticalLists(){
        for(kind in listOf("android.widget.HorizontalScrollView","ViewPager2","android.view.View","custom.Widget"))
            assertTrue(SkyScroll.moves(kind,null,null,450,1200,generic).isEmpty())
        assertTrue(SkyScroll.moves("RecyclerView",1,-1,720,1300,generic).isEmpty())
        assertTrue(SkyScroll.moves("RecyclerView",3,24,960,550,generic).isEmpty())
        assertTrue(SkyScroll.moves("RecyclerView",null,null,1000,300,generic).isEmpty())
    }
    @Test fun valueControlsAreExcludedEvenIfTheyAdvertiseDirectionalActions(){
        for(kind in listOf("NumberPicker","SeekBar","Slider","Spinner","RatingBar"))
            assertTrue(SkyScroll.moves(kind,10,1,100,800,generic+Down).isEmpty())
    }
}
