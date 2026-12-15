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
    private class Frame(val mask:Rect,val appTop:Int,val keyboardTop:Int,val result:CompletableDeferred<String> = CompletableDeferred())
    private val pending=AtomicReference<Frame?>()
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
                val request=pending.getAndSet(null) ?: return@use
                try {
                    val plane=it.planes.first()
                    check(plane.pixelStride==4 && it.width==width && it.height==height)
                    val bitmap=createBitmap(plane.rowStride/4,height)
                    val output=createBitmap(480,800)
                    try {
                        bitmap.copyPixelsFromBuffer(plane.buffer)
                        val canvas=Canvas(output)
                        val paint=Paint(Paint.FILTER_BITMAP_FLAG)
                        canvas.drawBitmap(bitmap,Rect(0,0,width,height),Rect(0,0,480,800),paint)
                        paint.color=Color.BLACK
                        canvas.drawRect(0f,0f,480f,maxOf(41,request.appTop).toFloat(),paint)
                        canvas.drawRect(0f,minOf(753,request.keyboardTop).toFloat(),480f,800f,paint)
                        val r=request.mask
                        canvas.drawRect(r.left*480f/w-6,r.top*800f/h-6,r.right*480f/w+6,r.bottom*800f/h+6,paint)
                        val bytes=ByteArrayOutputStream()
                        check(output.compress(Bitmap.CompressFormat.JPEG,74,bytes))
                        request.result.complete(Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP))
                    } finally {bitmap.recycle();output.recycle()}
                }catch(e:Exception){request.result.completeExceptionally(e)}
            }
        },Handler(thread.looper))
        display=checkNotNull(projection.createVirtualDisplay("AIDE Skydive",width,height,
            context.resources.displayMetrics.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,null,null))
    }
    suspend fun jpeg(overlay:SkyOverlay,appTop:Int,keyboardTop:Int):String {
        val request=Frame(overlay.mask(),appTop,keyboardTop)
        check(pending.compareAndSet(null,request))
        try {
            // Invalidate the masked status area so static screens also produce a new buffer.
            overlay.state("读取画面")
            return withTimeout(4500){request.result.await()}
        } finally {pending.compareAndSet(request,null)}
    }
    fun close(){
        pending.getAndSet(null)?.result?.cancel()
        projection.unregisterCallback(callback)
        display?.release()
        projection.stop()
        reader.close()
        thread.quitSafely()
    }
}
