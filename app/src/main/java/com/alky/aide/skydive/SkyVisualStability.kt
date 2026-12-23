package com.alky.aide

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Compare only the 480 × 800 masked JPEGs already approved for observation.
 * Never keep a bitmap or the decoded pixels between observations. */
internal object SkyVisualStability {
    private const val width=480
    private const val height=800
    private const val tile=16
    private const val columns=width/tile
    private const val rows=height/tile
    private const val digestBytes=32
    private const val radius=48

    private fun comparable(a:SkyFrame,b:SkyFrame)=
        a.id.isNotBlank() && b.id.isNotBlank() && a.id!=b.id &&
        a.windowImage && b.windowImage && !a.controlsOnly && !b.controlsOnly &&
        a.windowKey==b.windowKey && a.controls==b.controls && !SkyVisual.blocked(a.controls) &&
        a.jpeg.isNotBlank() && b.jpeg.isNotBlank()

    fun sameScene(first:SkyFrame,next:SkyFrame):Boolean {
        if(!comparable(first,next))return false
        if(first.jpeg==next.jpeg)return true
        if(first.windowKey.isBlank())return false
        val before=fingerprint(first.jpeg) ?: return false
        return before.sameScene(fingerprint(next.jpeg) ?: return false)
    }

    fun sameTarget(first:SkyFrame,next:SkyFrame,x:Int,y:Int):Boolean =
        comparable(first,next) && first.windowKey.isNotBlank() &&
            sameTarget(first.jpeg,next.jpeg,x,y)

    // SkyVisual.tap has already validated the live window, owner and masks.
    // Re-check at dispatch even if a pair of model proposals agreed earlier.
    fun sameTarget(first:String,next:String,x:Int,y:Int):Boolean {
        if(x !in 0 until width || y !in 0 until height || first.isBlank() || next.isBlank())return false
        if(first==next)return true
        val before=fingerprint(first) ?: return false
        return before.sameTarget(fingerprint(next) ?: return false,x,y)
    }

    fun fingerprint(jpeg:String):Grid? {
        if(!jpeg.startsWith("/9j/") || jpeg.length>310023)return null
        return try {
            val data=Base64.decode(jpeg,Base64.NO_WRAP)
            val options=BitmapFactory.Options().apply {inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(data,0,data.size,options)
            if(options.outWidth!=width || options.outHeight!=height)return null
            options.inJustDecodeBounds=false
            options.inPreferredConfig=Bitmap.Config.ARGB_8888
            val image=BitmapFactory.decodeByteArray(data,0,data.size,options) ?: return null
            try {
                if(image.rowBytes!=width*4 || image.height!=height || image.config!=Bitmap.Config.ARGB_8888)return null
                val buffer=ByteBuffer.allocate(width*height*4)
                image.copyPixelsToBuffer(buffer)
                grid(buffer.array())
            } finally {image.recycle()}
        } catch(_:RuntimeException){null}
    }

    // One digest per JPEG macroblock. A moving spinner elsewhere can affect
    // a few blocks but even one changed pixel around a tap invalidates it.
    internal fun grid(rgba:ByteArray):Grid {
        require(rgba.size==width*height*4)
        val digest=MessageDigest.getInstance("SHA-256")
        val hashes=ByteArray(rows*columns*digestBytes)
        val pixels=ByteArray(tile*tile*4)
        for(r in 0 until rows)for(c in 0 until columns){
            var offset=4*(r*tile*width+c*tile)
            for(line in 0 until tile){
                rgba.copyInto(pixels,line*tile*4,offset,offset+tile*4)
                offset+=width*4
            }
            digest.update(pixels)
            digest.digest(hashes,(r*columns+c)*digestBytes,digestBytes)
        }
        return Grid(hashes)
    }

    internal class Grid(private val hashes:ByteArray) {
        fun sameScene(other:Grid)=matches(other,limit=30)
        fun sameTarget(other:Grid,x:Int,y:Int)=
            x in 0 until width && y in 0 until height && matches(other,limit=60,x=x,y=y)

        // Limit change to 2% of blocks for a reading, 4% for a tap with
        // an entirely unchanged neighbourhood. Never average away tiny labels.
        private fun matches(other:Grid,limit:Int,x:Int=-1,y:Int=-1):Boolean {
            var changed=0
            for(block in 0 until rows*columns){
                val start=block*digestBytes
                for(index in start until start+digestBytes){
                    if(hashes[index]==other.hashes[index])continue
                    if(++changed>limit)return false
                    if(x>=0){
                        val left=block%columns*tile
                        val top=block/columns*tile
                        if(left<=x+radius && left+tile>x-radius && top<=y+radius && top+tile>y-radius)return false
                    }
                    break
                }
            }
            return true
        }
    }
}
