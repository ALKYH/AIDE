package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class ScrollMotionTest {
    @Test fun arrivalBlurClearsBeforePreviewOrResult(){
        assertEquals(0,toolArrivalBlur(0f))
        val levels=(1..100).map {toolArrivalBlur(it/100f)}
        assertEquals(scrollBlurSteps,levels.first())
        assertTrue(levels.zipWithNext().all {it.first>=it.second})
        assertTrue(levels[27] in 1 until scrollBlurSteps)
        assertTrue(levels.drop(53).all {it==0})
    }

    @Test fun autoFollowShowsShortScrollBurstsThenReleases(){
        assertEquals(0f,autoScrollSample(.5f))
        val velocity=ScrollVelocity()
        assertEquals(0,velocity.step(autoScrollSample(0f),16f))
        val burst=List(5){velocity.step(autoScrollSample(4.4f),16f)}
        assertTrue(burst.last() in 1..scrollBlurSteps)
        assertEquals(0,List(10){velocity.step(0f,16f)}.last())
        assertEquals(-autoScrollSample(6f),autoScrollSample(-6f))
        assertTrue(ScrollVelocity().step(autoScrollSample(31f),16f)>0)
    }

    @Test fun readingSpeedAndIsolatedNoiseStaySharp(){
        val speed=ScrollVelocity()
        repeat(45){assertEquals(0,speed.step(12f,16f))}
        assertEquals(0,ScrollVelocity().step(16f,16f))
    }
    @Test fun scalesWithSpeedInBothDirectionsAndReleasesQuickly(){
        fun peak(dpPerSecond:Int,fps:Int):Int {
            val v=ScrollVelocity()
            var level=0
            repeat(fps/2){level=v.step(dpPerSecond.toFloat()/fps,1000f/fps)}
            return level
        }
        val medium=peak(2400,60)
        assertTrue(medium in 1 until scrollBlurSteps)
        assertEquals(medium,peak(-2400,120))
        assertEquals(medium,peak(2400,30))
        assertEquals(scrollBlurSteps,peak(8800,120))
        val v=ScrollVelocity()
        val rise=List(10){v.step(-72f,16f)}
        val fall=List(8){v.step(0f,16f)}
        assertTrue(rise.zipWithNext().all {it.first<=it.second})
        assertTrue(fall.zipWithNext().all {it.first>=it.second})
        assertTrue(fall.first()>0)
        assertEquals(0,fall.last())
    }
}
