package com.alky.aide

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.media.Image
import android.util.Base64
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference

/** Drain buffers without retaining them. Only encode a frame on an explicit observation. */
internal class SkyCapture(private val projection:MediaProjection,private val w:Int,private val h:Int,
    private val context:Context,private val stop:()->Unit){
    private val width=480
    private val height=(h*width/w).coerceAtLeast(1)
    private val thread=HandlerThread("sky-capture").also {it.start()}
    private val reader=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,3)
    private var display:VirtualDisplay?=null
    private class Frame(val mask:Rect,val covers:List<Rect>,val area:SkyArea,val result:CompletableDeferred<String> = CompletableDeferred())
    private val pending=AtomicReference<Frame?>()
    // Only a coarse luminance grid survives between frames. Never encode or queue
    // unsolicited buffers. The approved observation supplies the reference and masks.
    private class Grid(val mask:Rect,val top:Int,val bottom:Int,val samples:IntArray){
        val updated=CompletableDeferred<Unit>()
    }
    // Wake local postcondition checks as soon as a new screen is detected.
    // A timeout still triggers a semantic read for small text-only changes.
    suspend fun awaitChange(timeout:Long){
        val grid=reference.get() ?: return
        if(grid.samples.isNotEmpty())kotlinx.coroutines.withTimeoutOrNull(timeout){grid.updated.await()}
    }
    private val reference=AtomicReference<Grid?>()
    val changed get()=reference.get()?.let {it.samples.isEmpty()}==true
    fun pause(){reference.set(null)}
    private var nextSample=0L
    private fun sample(plane:Image.Plane,mask:Rect,top:Int,bottom:Int):IntArray {
        val pixels=plane.buffer
        val stride=plane.rowStride
        return IntArray(40*64){i->
            val x=i%40*12+6
            val y=i/40*800/64+6
            if(y !in top until bottom || mask.contains(x*w/480,y*h/800))0
            else {
                val pos=y*height/800*stride+x*4
                ((pixels[pos].toInt() and 255)+2*(pixels[pos+1].toInt() and 255)+(pixels[pos+2].toInt() and 255))/4
            }
        }
    }
    private fun track(image:Image){
        val ref=reference.get() ?: return
        val now=SystemClock.elapsedRealtime()
        if(ref.samples.isEmpty() || now<nextSample)return
        nextSample=now+90
        val values=sample(image.planes.first(),ref.mask,ref.top,ref.bottom)
        if(values.indices.count {k->kotlin.math.abs(values[k]-ref.samples[k])>38}>=110)
            if(reference.compareAndSet(ref,Grid(ref.mask,ref.top,ref.bottom,IntArray(0))))ref.updated.complete(Unit)
    }
    private val callback=object:MediaProjection.Callback(){
        override fun onStop()=stop()
        override fun onCapturedContentResize(width:Int,height:Int){
            if(width!=w || height!=h)stop()
        }
    }
    fun start(){
        projection.registerCallback(callback,Handler(Looper.getMainLooper()))
        reader.setOnImageAvailableListener({source->
            val img=runCatching {source.acquireLatestImage()}.getOrNull() ?: return@setOnImageAvailableListener
            img.use {
                val request=pending.getAndSet(null)
                if(request==null){
                    runCatching {track(it)}
                    return@use
                }
                try {
                    val plane=it.planes.first()
                    check(plane.pixelStride==4 && it.width==width && it.height==height)
                    val mask=Rect(request.mask).apply {inset(-w/40,-h/40)}
                    val top=request.area.top
                    val bottom=request.area.bottom
                    val grid=Grid(mask,top,bottom,sample(plane,mask,top,bottom))
                    reference.set(grid)
                    if(!request.result.isActive)reference.compareAndSet(grid,null)
                    val bitmap=createBitmap(plane.rowStride/4,height)
                    val output=createBitmap(480,800)
                    try {
                        bitmap.copyPixelsFromBuffer(plane.buffer)
                        val canvas=Canvas(output)
                        val paint=Paint(Paint.FILTER_BITMAP_FLAG)
                        canvas.drawBitmap(bitmap,Rect(0,0,width,height),Rect(0,0,480,800),paint)
                        paint.color=Color.BLACK
                        canvas.drawRect(0f,0f,480f,top.toFloat(),paint)
                        canvas.drawRect(0f,bottom.toFloat(),480f,800f,paint)
                        canvas.drawRect(0f,0f,request.area.left.toFloat(),800f,paint)
                        canvas.drawRect(request.area.right.toFloat(),0f,480f,800f,paint)
                        for(r in request.covers)
                            canvas.drawRect(r.left*480f/w-6,r.top*800f/h-6,r.right*480f/w+6,r.bottom*800f/h+6,paint)
                        val bytes=ByteArrayOutputStream()
                        check(output.compress(Bitmap.CompressFormat.JPEG,74,bytes))
                        request.result.complete(Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP))
                    } finally {bitmap.recycle();output.recycle()}
                }catch(e:Exception){request.result.completeExceptionally(e)}
            }
        },Handler(thread.looper))
        display=checkNotNull(projection.createVirtualDisplay("AIDE phone-use",width,height,
            context.resources.displayMetrics.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,null,null))
    }
    // Legacy projection includes other windows. Mask reported windows above
    // the active application, including IME, system panels and floating apps.
    // AIDE's own bubble is also covered when absent from the accessibility tree.
    private suspend fun covers(overlay:SkyOverlay):List<Rect>{
        val bubble=overlay.mask()
        val service=SkyAccessibility.connected ?: return listOf(bubble)
        val scope=SkyWindowScope(null)
        val windows=scope.windows(service)
        val app=scope.application(windows) ?: error(skyStaleFrame)
        return buildList {
            add(bubble)
            windows.filter {it.layer>app.layer}.forEach {window->
                val bounds=Rect().also {window.getBoundsInScreen(it)}
                if(!bounds.isEmpty)add(bounds)
            }
        }
    }
    suspend fun jpeg(overlay:SkyOverlay,area:SkyArea):String {
        overlay.state("读取画面")
        val masks=covers(overlay)
        val request=Frame(masks.first(),masks,area)
        check(pending.compareAndSet(null,request))
        try {
            // Invalidate the masked status area so static screens also produce a new buffer.
            overlay.state("读取画面",refresh=true)
            val result=withTimeout(4500){request.result.await()}
            check(covers(overlay)==masks){skyStaleFrame}
            return result
        } finally {request.result.cancel();pending.compareAndSet(request,null)}
    }
    fun close(){
        pause()
        pending.getAndSet(null)?.result?.cancel()
        projection.unregisterCallback(callback)
        display?.release()
        projection.stop()
        reader.close()
        thread.quitSafely()
    }
}
