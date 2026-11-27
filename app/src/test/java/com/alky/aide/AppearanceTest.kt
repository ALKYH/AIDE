package com.alky.aide

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @Test fun acceptsOnlyFullRgbInput(){
        assertEquals("00AA1F",accentHex(" #00aa1f "))
        for(invalid in listOf("ABC","#11223344","red","##000000","GG0000"))assertNull(accentHex(invalid))
    }

    @Test fun customAccentKeepsTextReadableInBothThemes(){
        for(dark in listOf(true,false))for(seed in listOf(Color.White,Color.Black,Color.Blue,Color.Yellow,Color(0xff777777))){
            val scheme=accentScheme(if(dark)studioDark else studioLight,seed,dark)
            val pairs=listOf(scheme.primary to scheme.surface,scheme.onPrimary to scheme.primary,
                scheme.onPrimaryContainer to scheme.primaryContainer,scheme.onSecondaryContainer to scheme.secondaryContainer)
            for((fg,bg) in pairs){
                val a=fg.luminance();val b=bg.luminance()
                assertTrue("contrast for $seed in dark=$dark",(maxOf(a,b)+.05f)/(minOf(a,b)+.05f)>=4.49f)
            }
        }
    }
}
