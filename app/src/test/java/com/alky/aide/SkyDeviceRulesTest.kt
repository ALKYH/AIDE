package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyDeviceRulesTest {
    private val pkg="org.example.app"
    private val uid=10153
    private val focus="""
        mCurrentFocus=null
        mCurrentFocus=Window{abcd u0 org.example.app/.Home}
        mFocusedApp=ActivityRecord{123 u0 org.example.app/.Home t4}
    """
    private val details="""
        Window #2 Window{abcd u0 org.example.app/.Home}:
        mDisplayId=0 rootTaskId=4
        mOwnerUid=10153 showForAllUsers=false
        mAttrs= fl=KEEP_SCREEN_ON
        mHasSurface=true mViewVisibility=0x0
        mWindowingMode=fullscreen
        mFrame=[0,0][1080,2400]
        Window #3 Window{fff u0 other.pkg/.Secure}: fl=SECURE
    """
    @Test fun candidatesAreLocalApps(){
        assertTrue(SkyDeviceRules.candidate(pkg,uid,10154))
        for(forbidden in listOf("com.alky.aide","android","com.android.settings","a.payment","bad /pkg","moe.shizuku.privileged.api"))
            assertFalse(SkyDeviceRules.candidate(forbidden,uid,10154))
        for(other in listOf(1000,10154,110153,-1))assertFalse(SkyDeviceRules.candidate(pkg,other,10154))
    }
    @Test fun crossAppOrAmbiguousFocusStops(){
        assertEquals("abcd",SkyDeviceRules.focus(focus,pkg,uid))
        for(bad in listOf(focus+focus,focus.replaceFirst(pkg,pkg+"2"),focus.replace("u0","u1"),
            focus.substringBefore("mFocusedApp"),"mCurrentFocus=null"))
            assertThrows(IllegalStateException::class.java){SkyDeviceRules.focus(bad,pkg,uid)}
    }
    @Test fun onlyVisibleFullscreenBoundToExactOwner(){
        assertEquals(1080 to 2400,SkyDeviceRules.bounds(details,"abcd",pkg,uid))
        for(replace in listOf("10153" to "101530","fl=" to "fl=SECURE ","fullscreen" to "freeform",
            "mHasSurface=true" to "mHasSurface=false","mDisplayId=0" to "mDisplayId=1","[0,0]" to "[0,40]"))
            assertThrows(IllegalStateException::class.java){SkyDeviceRules.bounds(details.replace(replace.first,replace.second),"abcd",pkg,uid)}
    }
    @Test fun showOnlyUnambiguousButtonNames(){
        val controls="button [20,350,98,475] 7\nbutton [145,351,217,475] 8\n"
        assertEquals("7",SkyDeviceRules.buttonAt(controls,59,432))
        assertNull(SkyDeviceRules.buttonAt(controls+controls,59,432))
        assertNull(SkyDeviceRules.buttonAt(controls,98,432))
    }
    @Test fun keyboardMaskAndInputUseTheSameLimit(){
        val ime="InsetsSource type=ITYPE_IME frame=[0,1517][1080,2400] visible=true"
        val shown="ty=INPUT_METHOD mViewVisibility=0x0 isVisible=true mHasSurface=true"
        val top=SkyDeviceRules.keyboardTop(ime,shown,2400)
        assertEquals(499,top)
        assertEquals(800,SkyDeviceRules.keyboardTop(ime.replace("true","false"),"",2400))
        assertThrows(IllegalStateException::class.java){SkyDeviceRules.keyboardTop("",shown,2400)}
        assertThrows(IllegalArgumentException::class.java){SkyDeviceRules.input(2,217,600,217,300,"",1080,2400,top)}
        assertThrows(IllegalArgumentException::class.java){SkyDeviceRules.input(2,217,300,217,600,"",1080,2400,top)}
        assertEquals("tap",SkyDeviceRules.input(1,217,400,0,0,"",1080,2400,top)[1])
    }

    private fun input(op:Int,x:Int=60,y:Int=432,text:String="Hello AIDE")=
        SkyDeviceRules.input(op,x,y,260,500,text,1080,2400)
    @Test fun argumentsAreSeparateAndBounded(){
        assertEquals(listOf("/system/bin/input","tap","135","1297"),input(1))
        assertEquals("swipe",input(2)[1])
        assertEquals(listOf("/system/bin/input","text","Hello%sAIDE"),input(3))
        assertEquals("KEYCODE_BACK",input(4).last())
        for(x in listOf(-1,0,4,475,480))assertThrows(IllegalArgumentException::class.java){input(1,x=x)}
        for(y in listOf(40,753,800))assertThrows(IllegalArgumentException::class.java){input(2,y=y)}
        for(text in listOf("a%s","", "a\nb","a;id","a".repeat(161)))assertThrows(IllegalArgumentException::class.java){input(3,text=text)}
        assertThrows(IllegalStateException::class.java){input(5)}
    }
}
