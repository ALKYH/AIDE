package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class SkyCanvasTest {
    private val request="在画布的空心方框中心画一个点"
    private val before=SkyFrame("a","first","""Foreground package: sample.pad
button [12,72,80,128] Bucket fill
button [90,72,155,128] Eraser
button [165,72,242,128] Eyedropper
button [252,72,334,128] Change color
button [421,141,476,190] Undo""",windowImage=true,windowKey="sample.pad:10002:1")
    private val after=before.copy(id="b",jpeg="second")
    private val ink=0xf17e00
    private fun page(color:Int=0xffffff)=IntArray(480*800){color}
    private fun IntArray.block(l:Int,t:Int,r:Int,b:Int,color:Int=ink){
        for(y in t..b)for(x in l..r)this[y*480+x]=color
    }
    private fun IntArray.frame(cx:Int,cy:Int,rx:Int=63,ry:Int=49){
        block(cx-rx,cy-ry,cx+rx,cy+ry)
        block(cx-rx+10,cy-ry+8,cx+rx-10,cy+ry-8,0xffffff)
    }
    private fun square()=page().apply {frame(329,550)}
    private fun locate(image:IntArray)=SkyCanvas.locate(request,before,image)

    @Test fun explicitDrawingOnlyWithNoQuotedOrDeniedActions(){
        assertTrue(SkyCanvas.requested(request))
        assertTrue(SkyCanvas.requested("读取计算器和画布上的数字，计算总和。$request。在记事本新建草稿。"))
        assertTrue(SkyCanvas.requested("Place a dot in the center of the circle on the canvas"))
        for(other in listOf("把「$request」录入标题","在画板上点一下","画布中的空心圆中心是什么颜色",
            "在矩形正中点击","在画布中不要点击方框中心","在画布方框中心点两次","$request。$request","用红色在画布的空心圆中心画一个点",
            "在画布上长按图形中心","Double click the center of the square on the canvas"))
            assertFalse(other,SkyCanvas.requested(other))
    }

    @Test fun selectTheEnclosureNotTheCenterOfAllInk(){
        val canvas=square().apply {
            block(68,230,80,368)
            block(68,360,153,368)
            block(154,230,166,417)
        }
        val target=checkNotNull(locate(canvas))
        assertEquals(329,target.x)
        assertEquals(550,target.y)
        assertNull(SkyCanvas.locate("在画布的空心圆中心画一个点",before,canvas))
        assertNotNull(SkyCanvas.locate("在画布的图形中心画一个点",before,canvas))
        val wide=page().apply {frame(232,367,148,60)}
        assertNotNull(SkyCanvas.locate("在画板的矩形正中点一下",before,wide))
        assertNull(locate(wide))
    }

    @Test fun nonUniformScalingAndDarkPaperStillGiveACenter(){
        val canvas=page(0x191915)
        for(y in 0 until 800)for(x in 0 until 480){
            val a=(x-121)/72.0
            val b=(y-313)/56.0
            if(a*a+b*b in 0.70..1.0)canvas[y*480+x]=0x9ae1ff
        }
        val point=checkNotNull(SkyCanvas.locate("在画布的空心圆中心画一个点",before,canvas))
        assertEquals(121,point.x)
        assertEquals(313,point.y)
        assertNull(locate(canvas))
    }

    @Test fun refuseUnclearShapesAndSemanticControls(){
        assertNull(locate(page()))
        assertNull(locate(square().apply {frame(125,302)}))
        assertNull(locate(square().apply {block(323,480,336,526,0xffffff)}))
        assertNull(locate(square().apply {block(314,537,341,566)}))
        assertNull(locate(page().apply {frame(120,222,22,20)}))
        assertNull(locate(IntArray(8)))
        for(frame in listOf(before.copy(windowKey=""),before.copy(windowImage=false),before.copy(controlsOnly=true),
            before.copy(controls="Foreground package: sample.pad"),before.copy(controls=before.controls+"\nWeb content"),
            before.copy(controls=before.controls+"\nbutton [307,520,360,591] OK"),
            before.copy(controls=before.controls+"\nview [309,518,360,590] 删除"),
            before.copy(controls=before.controls+"\nInput [50,400,180,435] Title (empty)"),
            before.copy(controls=before.controls+"\nview [20,317,92,360] OTP")))
            assertNull(SkyCanvas.locate(request,frame,square()))
    }

    @Test fun verifyNewInkOnTargetOnly(){
        val original=square()
        val point=checkNotNull(locate(original))
        val motion=square().apply {block(20,172,42,191)}
        val marked=motion.clone().apply {block(321,544,337,556)}
        fun accepted(pixels:IntArray,frame:SkyFrame=after)=SkyCanvas.verified(before,frame,point,original,pixels)
        assertTrue(accepted(marked))
        assertFalse(accepted(motion))
        assertFalse(accepted(marked,after.copy(windowKey="sample.pad:10002:3")))
        assertFalse(accepted(marked,after.copy(id="a")))
        assertFalse(accepted(marked,after.copy(controls=after.controls+"\nbutton [320,533,360,566] Confirm")))
        assertFalse(accepted(square().apply {block(345,554,367,575)}))
        assertFalse(accepted(square().apply {block(267,501,391,599)}))
        assertFalse(accepted(marked.clone().apply {block(0,199,479,460)}))
    }
}
