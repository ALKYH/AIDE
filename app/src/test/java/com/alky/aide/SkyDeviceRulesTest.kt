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
    @Test fun primaryFocusAndInsetsIgnoreOtherDisplays(){
        val other="Display: mDisplayId=8\n"+focus.replace("abcd","abcd2").replace(pkg,"other.pkg")+
            "\nmType=ime frame=[0,400][1080,2400] visible=true\n"
        val main="Display: mDisplayId=0 (organized)\n"+focus
        for(dump in listOf(main+other,other+main)){
            assertEquals("abcd",SkyDeviceRules.focus(dump,pkg,uid))
            assertEquals(800,SkyDeviceRules.keyboardTop(dump,"",2400))
        }
        for(bad in listOf(other,main+main,main+"DUMP TIMEOUT")){
            assertThrows(IllegalStateException::class.java){SkyDeviceRules.focus(bad,pkg,uid)}
        }
    }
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
        assertEquals(SkyDeviceRules.Geometry(1080,2400,0,800),SkyDeviceRules.geometry(details,"abcd",pkg,uid))
        for(replace in listOf("10153" to "101530","fl=" to "fl=SECURE ","fullscreen" to "freeform",
            "mHasSurface=true" to "mHasSurface=false","mDisplayId=0" to "mDisplayId=1","[0,0]" to "[0,40]"))
            assertThrows(IllegalStateException::class.java){SkyDeviceRules.geometry(details.replace(replace.first,replace.second),"abcd",pkg,uid)}
    }
    @Test fun followsOnlyTheFocusedAppForThisUser(){
        assertEquals(pkg,SkyDeviceRules.foreground(focus,10154))
        assertThrows(IllegalStateException::class.java){SkyDeviceRules.foreground(focus.replaceFirst("u0","u1"),10154)}
        assertThrows(IllegalStateException::class.java){SkyDeviceRules.foreground(focus+focus,10154)}
    }
    @Test fun modernAndInsetWindowFramesKeepDisplayCoordinates(){
        val frame="mFrame=[0,0][1080,2400]"
        val modern="Frames: parent=[0,0][1200,2670] display=[0,0][1200,2670] frame=[0,90][1200,2610] last=[0,0][1,1]"
        fun read(replacement:String)=SkyDeviceRules.geometry(details.replace(frame,replacement),"abcd",pkg,uid)
        assertEquals(SkyDeviceRules.Geometry(1200,2670,27,782),read(modern))
        assertEquals(read(modern),read(modern.replace("[0,90][1200,2610]","Rect(0, 90 - 1200, 2610)")))
        assertEquals(read(modern),read("mFullConfiguration={winConfig={ mBounds=Rect(0, 0 - 1200, 2670)}}\n mFrame=[0,90][1200,2610]"))
        assertEquals(read(frame),read("Frames: display=[0,0][1080,2400]\n mBounds=Rect(0, 0 - 1080, 2400)"))
        for(bad in listOf("mLastFrame=[0,0][1080,2400]","InsetsSource mFrame=[0,0][1080,2400]",
            "mFrame=[0,0][0,0]",modern.replace("0,90","50,90"),modern+"\n mFrame=[0,0][1200,2670]",
            modern.replace("0,90","0,1000"),"mBounds=Rect(0, 0 - 1080, 2400)"))
            assertThrows(IllegalStateException::class.java){read(bad)}
    }
    @Test fun restrictsConsequentialTapTargetsButNotOrdinaryNavigation(){
        val tree="button [10,10,90,100] 7\nbutton [90,10,180,100] 发送\nTextView [90,110,160,150] Delete account"
        assertFalse(SkyDeviceRules.restrictedTap(tree,55,52))
        assertTrue(SkyDeviceRules.restrictedTap(tree,90,52))
        assertTrue(SkyDeviceRules.restrictedTap(tree,101,121))
        assertFalse(SkyDeviceRules.restrictedTap(tree,180,52))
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
    @Test fun chineseIsNeverPassedToShell(){
        assertTrue(input(3,text="上海 Tokyo，2026。").isEmpty())
        for(text in listOf("测试\n文字","北京;id","验证码","上海\u202e北京","字".repeat(161)))
            assertThrows(IllegalArgumentException::class.java){input(3,text=text)}
    }
    @Test fun edgeCoordinatesUseActualBarAndKeyboardGeometry(){
        assertEquals(listOf("0","0"),input(1,0,0).takeLast(2))
        assertEquals(listOf("1079","2399"),input(1,479,799).takeLast(2))
        val dump="InsetsSource type=statusBars frame=[0,0][720,45] visible=true\n"+
            "InsetsSource type=navigationBars frame=[0,1510][720,1560] visible=true"
        val geo=SkyDeviceRules.Geometry(720,1560,0,800)
        val area=SkyDeviceRules.visibleArea(dump,geo,800)
        assertTrue(area.contains(0,24))
        assertTrue(area.contains(479,773))
        assertFalse(area.contains(0,23))
        assertFalse(area.contains(479,774))
        assertEquals(510,SkyDeviceRules.visibleArea(dump,geo,510).bottom)
        assertEquals(SkyArea(),SkyDeviceRules.visibleArea(dump.replace("true","false"),geo,800))
        assertEquals(SkyArea(0,24,20,32),area.clip(-10,0,20,32))
        assertNull(area.clip(0,775,40,800))
        assertFalse(SkyArea().excludeBar(1510,0,1560,720,1560,720).contains(479,400))
    }
    @Test fun argumentsAreSeparateAndBounded(){
        assertEquals(listOf("/system/bin/input","tap","135","1297"),input(1))
        assertEquals("swipe",input(2)[1])
        assertEquals(listOf("/system/bin/input","text","Hello%sAIDE"),input(3))
        assertEquals("KEYCODE_BACK",input(4).last())
        for(x in listOf(-1,480))assertThrows(IllegalArgumentException::class.java){input(1,x=x)}
        for(y in listOf(-1,800))assertThrows(IllegalArgumentException::class.java){input(2,y=y)}
        for(text in listOf("a%s","", "a\nb","a;id","a".repeat(161)))assertThrows(IllegalArgumentException::class.java){input(3,text=text)}
        assertThrows(IllegalStateException::class.java){input(5)}
    }
}
