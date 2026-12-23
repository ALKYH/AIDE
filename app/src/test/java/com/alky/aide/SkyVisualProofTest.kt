package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyVisualProofTest {
    private val first=SkyFrame("A","masked image","Foreground package: demo.app",false)
    private val next=first.copy(id="B")
    @Test fun newTicketsAndIndependentMatchingTextAreRequired(){
        val proof=SkyVisualProof()
        assertFalse(proof.accept(first,"约 25 KM"))
        assertFalse(proof.accept(first,"约25km"))
        assertTrue(proof.accept(next,"约\u00a025 kM"))
        assertFalse(proof.accept(next.copy(id="C"),"约25km"))
    }
    @Test fun aChangedPageOrClaimInvalidatesTheEarlierReading(){
        for(change in listOf(next.copy(jpeg="other image"),next.copy(controls="Foreground package: other.app"))){
            val proof=SkyVisualProof()
            assertFalse(proof.accept(first,"15"))
            assertFalse(proof.accept(change,"15"))
            assertFalse(proof.accept(first,"15"))
        }
        val proof=SkyVisualProof()
        assertFalse(proof.accept(first,"25.00"))
        assertFalse(proof.accept(next,"2500"))
        proof.clear()
        assertFalse(proof.accept(first,"2500"))
    }
    @Test fun invalidOrPrivateEvidenceCannotActAsAVisualProof(){
        for(value in listOf(" ","[input]","密码","OTP","x".repeat(241))){
            val proof=SkyVisualProof()
            assertFalse(proof.accept(first,value))
            assertFalse(proof.accept(next,value))
        }
        for(frame in listOf(first.copy(controlsOnly=true),first.copy(jpeg=""),first.copy(id=""))){
            val proof=SkyVisualProof()
            assertFalse(proof.accept(first,"图表"))
            assertFalse(proof.accept(frame,"图表"))
            assertFalse(proof.accept(next,"图表"))
        }
    }
}
