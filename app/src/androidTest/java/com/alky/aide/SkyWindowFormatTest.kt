package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

// Android and the host JDK use different regular expression engines.
class SkyWindowFormatTest {
    @Test fun focusedWindowSupportsBothDumpFormats(){
        val dump="""
            mCurrentFocus=null
            mFocusedApp=null
            mCurrentFocus=Window{abcd u0 org.example.test/.Main}
            mFocusedApp=ActivityRecord{abc u0 org.example.test/.Main t5}
        """
        val app=SkyDeviceRules.foreground(dump,10154)
        assertEquals("org.example.test",app)
        val key=SkyDeviceRules.focus(dump,app,10153)
        val header="""
            Window #3 Window{abcd u0 org.example.test/.Main}:
            mOwnerUid=10153 mDisplayId=0 mAttrs={} fl=KEEP_SCREEN_ON
            mWindowingMode=fullscreen mHasSurface=true mViewVisibility=0x0
            mFullConfiguration={winConfig={ mBounds=Rect(0, 0 - 1200, 2670) }}
        """
        for(row in listOf("mFrame=[0,0][1200,2670]","Frames: parent=[0,0][1200,2670] display=[0,0][1200,2670] frame=[0,0][1200,2670]")){
            assertEquals(SkyDeviceRules.Geometry(1200,2670,0,800),SkyDeviceRules.geometry(header+row.trimIndent(),key,app,10153))
        }
    }
}
