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
        return compare(first.jpeg,next.jpeg)
    }

    fun sameTarget(first:SkyFrame,next:SkyFrame,x:Int,y:Int):Boolean =
        comparable(first,next) && first.windowKey.isNotBlank() &&
            sameTarget(first.jpeg,next.jpeg,x,y)

    // SkyVisual.tap has already validated the live window, owner and masks.
    // Re-check at dispatch even if a pair of model proposals agreed earlier.
    fun sameTarget(first:String,next:String,x:Int,y:Int):Boolean {
        if(x !in 0 until width || y !in 0 until height || first.isBlank() || next.isBlank())return false
        if(first==next)return true
        return compare(first,next,x,y)
    }

    // A live pair is available together. Compare opaque sRGB pixels directly
    // in 16-row strips instead of copying whole frames and hashing 3,000 tiles.
    // Only independent model readings need a persistent grid of digests.
    private fun compare(first:String,next:String,x:Int=-1,y:Int=-1):Boolean =
        decoded(first){a->decoded(next){b->comparePixels(a,b,x,y)}}==true

    private fun comparePixels(a:Bitmap,b:Bitmap,x:Int,y:Int):Boolean {
        val left=IntArray(width*tile)
        val right=IntArray(width*tile)
        var changed=0
        for(top in 0 until height step tile){
            a.getPixels(left,0,width,0,top,width,tile)
            b.getPixels(right,0,width,0,top,width,tile)
            if(left.contentEquals(right))continue
            for(start in 0 until width step tile){
                if(tileDiffers(left,right,start) && !withinChangeLimit(++changed,start,top,x,y))return false
            }
        }
        return true
    }

    private fun tileDiffers(left:IntArray,right:IntArray,start:Int):Boolean {
        for(row in 0 until tile){
            val offset=row*width+start
            for(i in offset until offset+tile)if(left[i]!=right[i])return true
        }
        return false
    }

    // At most 2% of blocks for a reading or 4% for a tap. A single pixel
    // change in a block touching the protected area cancels the tap.
    private fun withinChangeLimit(changed:Int,left:Int,top:Int,x:Int,y:Int):Boolean {
        if(x<0)return changed<=30
        return changed<=60 && (left>x+radius || left+tile<=x-radius || top>y+radius || top+tile<=y-radius)
    }

    fun fingerprint(jpeg:String):Grid?=decoded(jpeg){image->
        val buffer=ByteBuffer.allocate(width*height*4)
        image.copyPixelsToBuffer(buffer)
        grid(buffer.array())
    }

    private inline fun <T> decoded(jpeg:String,use:(Bitmap)->T):T? {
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
                if(image.width!=width || image.rowBytes!=width*4 || image.height!=height ||
                    image.config!=Bitmap.Config.ARGB_8888 || image.hasAlpha() || image.colorSpace?.isSrgb!=true)return null
                use(image)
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
        fun sameScene(other:Grid)=matches(other)
        fun sameTarget(other:Grid,x:Int,y:Int)=
            x in 0 until width && y in 0 until height && matches(other,x,y)

        private fun matches(other:Grid,x:Int=-1,y:Int=-1):Boolean {
            var changed=0
            for(block in 0 until rows*columns){
                val start=block*digestBytes
                for(index in start until start+digestBytes){
                    if(hashes[index]==other.hashes[index])continue
                    if(!withinChangeLimit(++changed,block%columns*tile,block/columns*tile,x,y))return false
                    break
                }
            }
            return true
        }
    }
}
