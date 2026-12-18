package com.alky.aide

import android.graphics.*
import android.graphics.drawable.Drawable
import androidx.core.graphics.PathParser

/** Draw the same 24-unit glyphs as WorkbenchDesign inside a service-owned window. */
internal class SkyIcon(name:String,color:Int):Drawable(){
    private val glyph=PathParser.createPathFromPathData(glyphs.getValue(name))
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color=color
        strokeCap=Paint.Cap.ROUND
        strokeJoin=Paint.Join.ROUND
        strokeWidth=1.85f
        style=if(name=="stop")Paint.Style.FILL else Paint.Style.STROKE
    }
    override fun draw(canvas:Canvas){
        val scale=minOf(bounds.width(),bounds.height())/24f
        val checkpoint=canvas.save()
        canvas.translate(bounds.exactCenterX()-12*scale,bounds.exactCenterY()-12*scale)
        canvas.scale(scale,scale)
        canvas.drawPath(glyph,ink)
        canvas.restoreToCount(checkpoint)
    }
    override fun setAlpha(alpha:Int){ink.alpha=alpha;invalidateSelf()}
    override fun setColorFilter(filter:ColorFilter?){ink.colorFilter=filter;invalidateSelf()}
    @Deprecated("Deprecated in Android")
    override fun getOpacity()=PixelFormat.TRANSLUCENT
}