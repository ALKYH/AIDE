package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyVisualTest {
    @Test fun sparseDetectsCanvasBetweenToolbarAndNavigation(){
        val chrome="Foreground package: demo.test\nbutton [24,60,96,122] Back\nactiveTab [12,654,207,754] Home"
        assertTrue(SkyVisual.sparse(""))
        assertTrue(SkyVisual.sparse(chrome))
        assertTrue(SkyVisual.sparse(chrome+"\nview [10,128,400,656] Plot"))
        assertTrue(SkyVisual.sparse(chrome+"\nScrollable [10,128,400,656]#panel#down"))
        assertFalse(SkyVisual.sparse(chrome+"\nview [20,150,126,178] A\nview [20,205,126,242] B\nview [20,270,126,306] C"))
    }
    @Test fun semanticInputsAndScrollingKeepTheirOwnPath(){
        for(line in listOf("Focused search field","Focused editable field","Web content",
            "Scrollable [10,90,410,700]#list#down\nview [30,210,390,265] Entry","button [130,90,250,128] [input]",
            "Input [20,80,360,128] Title (empty)")){
            assertFalse(line,SkyVisual.sparse("Foreground package: demo.test\n"+line))
        }
    }
    @Test fun noVisualFallbackForSensitiveLabels(){
        for(value in listOf("支付密码","Security code","Enter PASSWORD","Access token","OTP","验证码 321")){
            assertTrue(value,SkyVisual.blocked(value))
            assertFalse(value,SkyVisual.sparse("view [50,104,243,295] "+value))
        }
        assertFalse(SkyVisual.blocked("Photograph"))
    }
    @Test fun gestureNeedsSpecificApprovalAnUncoveredBodyAndNoNativeTarget(){
        val canvas="button [70,128,163,196] Menu\nview [310,280,400,390] 删除"
        fun allowed(x:Int,y:Int,approved:Boolean=true)=SkyVisual.canTap(canvas,x,y,65,585,approved)
        assertTrue(allowed(190,184))
        assertFalse(allowed(190,184,false))
        assertFalse(allowed(110,184))
        assertFalse(allowed(375,366))
        assertFalse(allowed(190,64))
        assertFalse(allowed(190,585))
        assertFalse(allowed(4,410))
        assertFalse(allowed(475,410))
        assertFalse(SkyVisual.canTap("",230,753,0,800,true))
        assertFalse(SkyVisual.canTap("Web content",200,350,0,800,true))
    }
    @Test fun redactionsRoundOutwardsAtFractionalScalesAndClamp(){
        assertEquals(38..95,SkyVisual.interval(101,201,1080,480))
        assertEquals(0..799,SkyVisual.interval(-40,3000,2400,800))
        assertEquals(0..6,SkyVisual.interval(0,1,2400,800))
        assertEquals(793..799,SkyVisual.interval(2399,2400,2400,800))
    }
}
