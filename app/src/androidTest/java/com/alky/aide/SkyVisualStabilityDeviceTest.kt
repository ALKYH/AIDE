package com.alky.aide

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Base64
import androidx.core.graphics.createBitmap
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Exercise the Android codec without a screen session, foreground app or network. */
class SkyVisualStabilityDeviceTest {
    private fun frame(id:String,indicator:Int=408,offset:Int=0,scale:Float=1f,width:Int=480,patch:Rect?=null):SkyFrame {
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
            if(patch!=null){
                paint.color=Color.GRAY
                canvas.drawRect(patch,paint)
            }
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

    @Test fun directComparisonMatchesFingerprintGridAcrossTilesAndChangeLimits(){
        val before=frame("before")
        val grid=checkNotNull(SkyVisualStability.fingerprint(before.jpeg))
        // Aligned grey rectangles change 30, 33, 60 and 66 blocks respectively.
        for(patch in listOf(Rect(112,144,128,160),Rect(127,159,129,161),Rect(478,798,480,800),
            Rect(64,64,224,112),Rect(64,64,240,112),Rect(64,64,224,160),Rect(64,64,240,160))){
            val after=frame("after",patch=patch)
            assertNotEquals(before.jpeg,after.jpeg)
            val changed=checkNotNull(SkyVisualStability.fingerprint(after.jpeg))
            assertEquals("$patch",grid.sameScene(changed),SkyVisualStability.sameScene(before,after))
            // The first two points straddle the 48-pixel exclusion boundary.
            for((x,y) in listOf(175 to 150,176 to 150,479 to 799,240 to 400)){
                assertEquals("$patch at $x,$y",grid.sameTarget(changed,x,y),
                    SkyVisualStability.sameTarget(before,after,x,y))
            }
        }
    }

    // Opt in with -e skyVisualTiming 1. Both paths include two JPEG decodes.
    @Test fun compareLivePairCost(){
        val args=androidx.test.platform.app.InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("skyVisualTiming")=="1")
        val a=frame("first")
        val b=frame("second",indicator=420)
        fun timed(grid:Boolean):Long {
            val start=System.nanoTime()
            val ok=if(grid){
                val left=checkNotNull(SkyVisualStability.fingerprint(a.jpeg))
                val right=checkNotNull(SkyVisualStability.fingerprint(b.jpeg))
                left.sameTarget(right,240,400)
            }else SkyVisualStability.sameTarget(a.jpeg,b.jpeg,240,400)
            val elapsed=System.nanoTime()-start
            assertTrue(ok)
            return elapsed/1000
        }
        repeat(10){timed(true);timed(false)}
        val old=LongArray(60)
        val live=LongArray(old.size)
        for(i in old.indices){
            if(i%2==0){old[i]=timed(true);live[i]=timed(false)}
            else {live[i]=timed(false);old[i]=timed(true)}
        }
        fun stats(us:LongArray):String {
            us.sort()
            return "medianUs=${(us[29]+us[30])/2} p95Us=${us[56]}"
        }
        android.util.Log.i("SkyQA","visual-pair n=60 grid ${stats(old)} direct ${stats(live)}")
    }
}
