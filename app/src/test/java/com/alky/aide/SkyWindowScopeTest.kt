package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyWindowScopeTest {
    @Test fun explicitBrokerPinsItsIdentityWithoutAnAutomaticRootFallback(){
        assertEquals("ShizukuRoot",virtualChannel("Shizuku",0,true,34))
        assertEquals("Shizuku",virtualChannel("自动",2000,true,34))
        assertEquals("Root",virtualChannel("Root",null,true,34))
        assertNull(virtualChannel("自动",0,true,34))
        assertNull(virtualChannel("Shizuku",null,true,34))
        assertNull(virtualChannel("Shizuku",1234,true,34))
        assertNull(virtualChannel("Shizuku",2000,false,34))
        assertNull(virtualChannel("Root",0,true,33))
    }

    @Test fun aScrollableContainerIsNotAnEmptyWindow(){
        assertTrue(hasPhoneControls("Scrollable [0,120,480,768]#list#down"))
        assertTrue(hasPhoneControls("Popup\nScrollable [0,0,400,700]#panel#up"))
        assertTrue(hasPhoneControls("button [0,100,100,200] OK"))
        assertFalse(hasPhoneControls("Popup\nWeb content\nFocused search field"))
    }

    @Test fun privateFocusDoesNotRequireGlobalActivation(){
        val virtual=SkyWindowScope(3)
        assertTrue(virtual.accepts(3,focused=true,active=false))
        assertTrue(virtual.accepts(3,focused=true,active=true))
        assertFalse(virtual.accepts(3,focused=false,active=true))
        assertFalse(virtual.accepts(0,focused=true,active=true))
        assertFalse(virtual.accepts(4,focused=true,active=false))
    }

    @Test fun invalidVirtualDisplayDoesNotTurnIntoDefaultDisplay(){
        assertThrows(IllegalArgumentException::class.java){SkyWindowScope(0)}
        assertThrows(IllegalArgumentException::class.java){SkyWindowScope(-1)}
        val main=SkyWindowScope(null)
        assertTrue(main.accepts(0,focused=true,active=true))
        assertFalse(main.accepts(0,focused=true,active=false))
        assertFalse(main.accepts(3,focused=true,active=true))
    }

    @Test fun frameKeysIncludeDisplayAndPreserveTheDefaultWindowFormat(){
        fun key(id:Int?)=SkyWindowScope(id).key("sample.target",10008,92)
        assertEquals("sample.target:10008:92",key(null))
        assertNotEquals(key(null),key(3))
        assertNotEquals(key(3),key(4))
        assertNotEquals(key(3),SkyWindowScope(3).key("sample.target",10009,92))
        assertNotEquals(key(3),SkyWindowScope(3).key("sample.target",10008,93))
    }

    @Test fun rejectsMainDisplayTasksEvenWhenTheTargetIsNotOnTop(){
        val dump="""
            Display #0 (activities from top to bottom):
              topResumedActivity=ActivityRecord{a123 u0 sample.front/.Main t16}
              * Hist  #1: ActivityRecord{b223 u0 sample.middle/.Nested t16}
              realActivity=sample.base/.View
              origActivity=sample.original/.Launcher
              Intent { flg=0x10000000 cmp=sample.start/.Screen }
            Display #3 (activities from top to bottom):
              topResumedActivity=ActivityRecord{dd23 u0 sample.private/.Main t20}
            Display #12 (activities from top to bottom):
              topResumedActivity=ActivityRecord{cc23 u0 sample.other/.Edit t21}
        """.trimIndent()
        for(pkg in listOf("sample.front","sample.middle","sample.base","sample.original","sample.start","sample.other")){
            assertFalse(pkg,VirtualScreenRules.available(dump,3,pkg))
        }
        assertTrue(VirtualScreenRules.available(dump,3,"sample.private"))
        assertTrue(VirtualScreenRules.available(dump,3,"sample.frontend"))
        assertFalse(VirtualScreenRules.available(dump,0,"sample.unused"))
        assertFalse(VirtualScreenRules.available(dump.substringAfter("Display #3"),3,"sample.unused"))
        assertFalse(VirtualScreenRules.available(dump+"\nDUMP TIMEOUT",3,"sample.unused"))
    }

    @Test fun focusIsBoundToExactlyOneWindowOnTheRequestedDisplay(){
        val dump="""
              Display: mDisplayId=12 (organized)
                mCurrentFocus=Window{fa561da u0 sample.mail/.Detail}
              Display: mDisplayId=2 (organized)
                mCurrentFocus=Window{1713dda u0 sample.notes/sample.notes.New}
              Display: mDisplayId=0 (organized)
                mCurrentFocus=Window{b9573c3 u0 sample.home/.Main}
        """.trimIndent()
        assertEquals("sample.notes/1713dda",VirtualScreenRules.focus(dump,2,"sample.notes"))
        assertEquals("sample.mail/fa561da",VirtualScreenRules.focus(dump,12,"sample.mail"))
        assertEquals("",VirtualScreenRules.focus(dump,2,"sample.mail"))
        assertEquals("",VirtualScreenRules.focus(dump,2,"sample.home"))
        assertEquals("",VirtualScreenRules.focus(dump,1,"sample.mail"))
        assertEquals("",VirtualScreenRules.focus(dump,0,"sample.home"))
        assertEquals("",VirtualScreenRules.focus(dump.replace("u0","u10"),2,"sample.notes"))
        val ambivalent=dump.replace("Display: mDisplayId=0","mCurrentFocus=Window{af u0 sample.notes/.Dialog}\nDisplay: mDisplayId=0")
        assertEquals("",VirtualScreenRules.focus(ambivalent,2,"sample.notes"))
    }
}
