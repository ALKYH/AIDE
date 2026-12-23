package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyVisualStabilityTest {
    private val first=SkyFrame("one","first image","Foreground package: demo.app",windowImage=true,windowKey="demo.app:10001:2")
    private val second=first.copy(id="two")

    private fun targetPixels()=ByteArray(480*800*4).apply {
        // Give the self-drawn target a contrasting outline.
        for(y in 379..421)for(x in 212..268)if(y==379 || y==421 || x==212 || x==268)
            this[4*(y*480+x)]=110
    }

    @Test fun aSmallBackgroundAnimationCanMoveWithoutMovingTheTarget(){
        val pixels=targetPixels()
        val before=SkyVisualStability.grid(pixels)
        for(y in 126..146)for(x in 386..428)pixels[4*(y*480+x)+1]=92
        val after=SkyVisualStability.grid(pixels)
        assertTrue(before.sameScene(after))
        assertTrue(before.sameTarget(after,240,400))
        assertFalse(before.sameTarget(after,406,138))
        assertFalse(before.sameTarget(after,-1,400))
        assertFalse(before.sameTarget(after,240,800))
    }
    @Test fun changingEvenOnePixelNearTheTargetInvalidatesTheLocation(){
        val pixels=targetPixels()
        val before=SkyVisualStability.grid(pixels)
        pixels[4*(400*480+240)+2]=1
        assertFalse(before.sameTarget(SkyVisualStability.grid(pixels),240,400))
        val moved=targetPixels()
        // Simulate a button shifted by one row.
        for(x in 212..268){
            moved[4*(379*480+x)]=0
            moved[4*(380*480+x)]=110
        }
        assertFalse(before.sameTarget(SkyVisualStability.grid(moved),240,400))
    }
    @Test fun aDifferentPageMustNotInheritASimilarLookingButton(){
        val pixels=targetPixels()
        val before=SkyVisualStability.grid(pixels)
        for(y in 80..223)for(x in 0..479)pixels[4*(y*480+x)]=35
        val after=SkyVisualStability.grid(pixels)
        assertFalse(before.sameScene(after))
        assertFalse(before.sameTarget(after,240,400))
    }
    @Test fun repeatedTicketsReplacedWindowsAndPrivateFieldsCannotAuthorizeAPoint(){
        assertTrue(SkyVisualStability.sameScene(first,second))
        assertTrue(SkyVisualStability.sameTarget(first,second,240,400))
        for(other in listOf(first,second.copy(windowKey="demo.app:10001:3"),second.copy(controlsOnly=true),
            second.copy(windowImage=false),second.copy(id=""),second.copy(controls=first.controls+"\nDialog"),
            second.copy(jpeg="unexpected image"))){
            assertFalse(SkyVisualStability.sameScene(first,other))
            assertFalse(SkyVisualStability.sameTarget(first,other,240,400))
        }
        val blocked=first.copy(controls="密码")
        assertFalse(SkyVisualStability.sameTarget(blocked,blocked.copy(id="different"),240,400))
    }
    @Test fun aMovingBackgroundDoesNotDispenseWithTwoIndependentReadings(){
        val pixels=targetPixels()
        val a=SkyVisualStability.grid(pixels)
        pixels[4*(112*480+90)]=100
        val b=SkyVisualStability.grid(pixels)
        val proof=SkyVisualProof {if(it==first.jpeg)a else b}
        val changed=second.copy(jpeg="second image")
        assertFalse(proof.accept(first,"41"))
        assertTrue(proof.accept(changed,"41"))
        assertFalse(proof.accept(first,"41"))
        assertFalse(proof.accept(changed,"42"))
        proof.clear()
        assertFalse(proof.accept(first,"41"))
        assertFalse(proof.accept(changed.copy(windowKey="demo.app:10001:3"),"41"))
        proof.clear()
        assertFalse(proof.accept(first.copy(windowKey=""),"41"))
        assertFalse(proof.accept(changed.copy(windowKey=""),"41"))
    }

    @Test fun blockCountAndTapProtectionBoundariesStayStrict(){
        val pixels=targetPixels()
        val before=SkyVisualStability.grid(pixels)
        // Change exactly one channel of one pixel per 16 × 16 block.
        for(i in 0..60){
            pixels[4*((i/30)*16*480+(i%30)*16)]=1
            if(i+1 !in listOf(30,31,60,61))continue
            val changed=SkyVisualStability.grid(pixels)
            assertEquals(i+1<=30,before.sameScene(changed))
            assertEquals(i+1<=60,before.sameTarget(changed,240,400))
        }
        val single=targetPixels()
        single[4*(144*480+112)]=1
        val changed=SkyVisualStability.grid(single)
        assertFalse(before.sameTarget(changed,175,150))
        assertTrue(before.sameTarget(changed,176,150))
        assertFalse(before.sameTarget(changed,64,150))
        assertTrue(before.sameTarget(changed,63,150))
    }
}
