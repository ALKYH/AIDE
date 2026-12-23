package com.alky.aide

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import androidx.core.graphics.createBitmap
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Exercise the Android codec without a screen session, foreground app or network. */
class SkyVisualStabilityDeviceTest {
    private fun frame(id:String,indicator:Int=408,offset:Int=0,scale:Float=1f,width:Int=480):SkyFrame {
        val image=createBitmap(width,800)
        try {
            val canvas=Canvas(image)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.drawColor(Color.WHITE)
            canvas.drawRect(0f,0f,480f,41f,paint)
            canvas.drawRect(0f,753f,480f,800f,paint)
            paint.color=Color.GREEN
            canvas.drawCircle(indicator.toFloat(),124f,5f,paint)
            canvas.translate(offset.toFloat(),0f)
            canvas.scale(scale,scale,240f,400f)
            paint.color=Color.BLUE
            canvas.drawRoundRect(208f,376f,272f,424f,10f,10f,paint)
            paint.color=Color.WHITE
            canvas.drawRect(232f,392f,248f,408f,paint)
            val buffer=ByteArrayOutputStream()
            check(image.compress(Bitmap.CompressFormat.JPEG,78,buffer))
            return SkyFrame(id,Base64.encodeToString(buffer.toByteArray(),Base64.NO_WRAP),
                "Foreground package: sample.demo",windowImage=true,windowKey="sample.demo:10001:12")
        } finally {image.recycle()}
    }

    @Test fun independentFramesWithAnAnimatedIndicatorRetainAStationaryTarget(){
        val before=frame("first")
        val after=frame("second",indicator=420)
        assertNotEquals(before.jpeg,after.jpeg)
        assertTrue(SkyVisualStability.sameScene(before,after))
        assertTrue(SkyVisualStability.sameTarget(before,after,240,400))
        assertFalse(SkyVisualStability.sameTarget(before,after,408,124))
        val proof=SkyVisualProof()
        assertFalse(proof.accept(before,"白色方块"))
        assertTrue(proof.accept(after,"白色方块"))
    }

    @Test fun shiftingScalingOrResizingInvalidatesTheOriginalPoint(){
        val before=frame("first")
        assertFalse(SkyVisualStability.sameTarget(before,frame("move",offset=1),240,400))
        assertFalse(SkyVisualStability.sameTarget(before,frame("zoom",scale=1.1f),240,400))
        val resized=frame("resize",width=472)
        assertFalse(SkyVisualStability.sameScene(before,resized))
        assertFalse(SkyVisualStability.sameTarget(before,resized,240,400))
    }
}
