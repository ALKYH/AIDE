package com.alky.aide

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Local files only. Video processing uses platform codecs, never a URL or shell. */
internal object AndroidMedia {
    private fun checkpoint(){
        if(Thread.currentThread().isInterrupted)throw InterruptedException()
    }
    private fun size(w:Int,h:Int,edge:Int,upscale:Boolean=false):Pair<Int,Int> {
        require(w>0 && h>0){"无法识别图像尺寸"}
        val scale=minOf(edge.toDouble()/maxOf(w,h),sqrt(8_000_000.0/w/h),if(upscale)Double.MAX_VALUE else 1.0)
        return (w*scale).roundToInt().coerceAtLeast(1) to (h*scale).roundToInt().coerceAtLeast(1)
    }

    fun writePdf(file:File,content:String,single:Boolean=false):String {
        if(!single)return renderPdf(file,content,1f,false)!!
        // Reflow instead of truncating or shrinking an entire bitmap.
        for(scale in listOf(1f,0.9f,0.8f)){
            renderPdf(file,content,scale,true)?.let {return it}
        }
        error("单页容量不足，请精简内容后重试，尚未创建文件")
    }

    private fun renderPdf(file:File,content:String,scale:Float,single:Boolean):String? {
        val paint=TextPaint(Paint.ANTI_ALIAS_FLAG)
        var pages=0
        val doc=PdfDocument()
        try {
            fun newPage():PdfDocument.Page {
                require(pages<80){"PDF 不能超过 80 页"}
                return doc.startPage(PdfDocument.PageInfo.Builder(595,842,++pages).create())
            }
            var page:PdfDocument.Page?=newPage()
            var y=52
            try {
                for(paragraph in content.lineSequence()){
                    checkpoint()
                    val level=WorkspaceAssets.headingLevel(paragraph)
                    val heading=level>0
                    val line=(if(heading)paragraph.drop(level+1) else paragraph).replace("\t","    ")
                    paint.textSize=(if(heading)(22f-2f*level).coerceAtLeast(14f) else 12f)*scale
                    paint.typeface=if(heading)Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    paint.color=if(heading)0xff215f56.toInt() else 0xff222b33.toInt()
                    val layout=StaticLayout.Builder.obtain(line,0,line.length,paint,499)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false)
                        .setLineSpacing(4f*scale,1f).build()
                    var first=0
                    while(first<layout.lineCount){
                        val top=layout.getLineTop(first)
                        var last=first
                        while(last<layout.lineCount && y+layout.getLineBottom(last)-top<=790)last++
                        if(last==first){
                            if(single)return null
                            doc.finishPage(checkNotNull(page))
                            page=null
                            page=newPage()
                            y=52
                            continue
                        }
                        val height=layout.getLineBottom(last-1)-top
                        val canvas=checkNotNull(page).canvas
                        canvas.save()
                        canvas.translate(48f,(y-top).toFloat())
                        canvas.clipRect(0,top,499,top+height)
                        layout.draw(canvas)
                        canvas.restore()
                        y+=height+(7*scale).roundToInt()
                        first=last
                    }
                }
            }finally{page?.let {doc.finishPage(it)}}
            file.outputStream().buffered().use {doc.writeTo(it)}
        }finally{doc.close()}
        checkpoint()
        return pdf(file){saved->
            check(saved.pageCount==pages){"PDF 页数与写入结果不一致"}
            saved.openPage(pages-1).use {check(it.width>0 && it.height>0){"PDF 末页无效"}}
            "PDF · ${saved.pageCount} 页"
        }
    }

    private inline fun <T> pdf(file:File,read:(PdfRenderer)->T):T=
        ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use {fd->
            PdfRenderer(fd).use {renderer->
                require(renderer.pageCount>0){"PDF 没有页面"}
                read(renderer)
            }
        }
    fun inspectPdf(file:File)=pdf(file){renderer->
        buildString {
            append("PDF · ${renderer.pageCount} 页")
            if(Build.VERSION.SDK_INT>=35){
                for(i in 0 until minOf(renderer.pageCount,8)){
                    checkpoint()
                    if(length>=12000)break
                    renderer.openPage(i).use {page->
                        append("\n第 ${i+1} 页\n")
                        for(block in page.textContents){
                            if(length>=12000)break
                            appendLine(block.text.take(12000-length))
                        }
                    }
                }
                if(length>=12000 || renderer.pageCount>8)append("\n… 预览已截断")
            }else append(" · 当前系统可将指定页转为图片")
        }
    }
    fun inspectImage(file:File):String {
        val info=BitmapFactory.Options().apply {inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,info)
        require(info.outWidth>0 && info.outHeight>0){"不支持该图片"}
        return "${info.outMimeType} · ${info.outWidth} × ${info.outHeight}"
    }
    private inline fun <T> video(file:File,read:MediaMetadataRetriever.()->T):T {
        val metadata=MediaMetadataRetriever()
        try{
            return file.inputStream().use {
                metadata.setDataSource(it.fd)
                metadata.read()
            }
        }finally{metadata.release()}
    }
    fun inspectVideo(file:File,verifyFrame:Boolean=false)=video(file){
        val mime=extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
        val w=extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: error("没有视频轨道")
        val h=extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        val duration=extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
        val rotation=extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: "0"
        if(verifyFrame){
            checkpoint()
            check(mime=="video/mp4" && (duration?.toLongOrNull() ?: 0L)>0){"MP4 格式或时长无效"}
            val (width,height)=size(w.toInt(),h?.toIntOrNull() ?: 0,64)
            val first=getScaledFrameAtTime(0L,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,width,height)
                ?: error("MP4 首帧无法解码")
            first.recycle()
        }
        "$mime · $w × $h · $duration ms · 旋转 $rotation°"+if(verifyFrame)" · 首帧可解码" else ""
    }
    private fun page(file:File,index:Int,edge:Int)=pdf(file){pdf->
        require(index in 1..pdf.pageCount){"页码应为 1 至 ${pdf.pageCount}"}
        pdf.openPage(index-1).use {page->
            val (w,h)=size(page.width,page.height,edge,true)
            val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }catch(e:Throwable){bitmap.recycle();throw e}
        }
    }
    private fun frame(file:File,ms:Int,edge:Int)=video(file){
        val duration=extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        require(duration==null || ms<duration){"指定时间超出视频长度"}
        val width=extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: error("无法识别视频宽度")
        val height=extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: error("无法识别视频高度")
        val (w,h)=size(width,height,edge)
        getScaledFrameAtTime(ms*1000L,MediaMetadataRetriever.OPTION_CLOSEST,w,h) ?: error("无法提取视频帧")
    }

    @Suppress("DEPRECATION")
    fun render(source:File,target:File,type:String,edge:Int,quality:Int,position:Int,isPdf:Boolean,isVideo:Boolean):String {
        val format=when(type){
            "png"->Bitmap.CompressFormat.PNG
            "webp"->if(Build.VERSION.SDK_INT>=30)Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            else->Bitmap.CompressFormat.JPEG
        }
        val bitmap=when {
            isPdf->page(source,position,edge)
            isVideo->frame(source,position,edge)
            else->ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)){decoder,info,_->
                val (w,h)=size(info.size.width,info.size.height,edge)
                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(w,h)
            }
        }
        val width=bitmap.width
        val height=bitmap.height
        try {
            checkpoint()
            val image=if(format==Bitmap.CompressFormat.JPEG && bitmap.hasAlpha()){
                Bitmap.createBitmap(bitmap.width,bitmap.height,Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.WHITE)
                    Canvas(this).drawBitmap(bitmap,0f,0f,null)
                }
            }else bitmap
            try {
                target.outputStream().buffered().use {check(image.compress(format,quality,it)){"图片编码失败"}}
            }finally{if(image!==bitmap)image.recycle()}
        }finally{bitmap.recycle()}
        checkpoint()
        // One small decode checks the encoded payload as well as its header.
        // Keep ImageDecoder's default rejection of partial images.
        val mime=if(type=="jpg")"image/jpeg" else "image/$type"
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(target)){decoder,info,_->
            check(info.mimeType==mime && info.size.width==width && info.size.height==height){"图片格式或尺寸与编码结果不一致"}
            val (w,h)=size(width,height,64)
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(w,h)
        }.recycle()
        return "$mime · $width × $height"
    }

    /** No re-encoding. The first video sample must be a sync frame; report the actual start. */
    fun clip(source:File,target:File,position:String):String {
        val (startMs,endMs)=WorkspaceAssets.clipRange(position)
        val duration=video(source){extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()}
        require(duration==null || endMs<=duration){"截取范围超出视频长度"}
        val start=startMs*1000L
        val end=endMs*1000L
        val extractor=MediaExtractor()
        try {
            source.inputStream().use {extractor.setDataSource(it.fd)}
            fun track(prefix:String)=(0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix)==true
            }
            val video=track("video/") ?: error("视频轨道不可用")
            val audio=track("audio/")
            extractor.selectTrack(video)
            extractor.seekTo(start,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val actual=extractor.sampleTime
            require(actual in 0 until end && extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC!=0){"无法定位起始关键帧"}
            if(audio!=null){
                extractor.selectTrack(audio)
                // The second seek may also position an audio sample before the keyframe.
                extractor.seekTo(actual,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val muxer=MediaMuxer(target.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val tracks=listOfNotNull(video,audio).associateWith {track->
                    val format=extractor.getTrackFormat(track)
                    val mime=format.getString(MediaFormat.KEY_MIME)
                    require(mime in setOf("video/avc","video/hevc","video/mp4v-es","audio/mp4a-latm")){"$mime 无法直接封装为 MP4"}
                    if(track==video && format.containsKey(MediaFormat.KEY_ROTATION))
                        muxer.setOrientationHint(format.getInteger(MediaFormat.KEY_ROTATION))
                    muxer.addTrack(format)
                }
                muxer.start()
                var buffer=ByteBuffer.allocateDirect(256*1024)
                val info=MediaCodec.BufferInfo()
                var frames=0
                while(true){
                    checkpoint()
                    val time=extractor.sampleTime
                    if(time<0 || time>=end)break
                    if(time>=actual){
                        val track=extractor.sampleTrackIndex
                        val flags=extractor.sampleFlags
                        require(flags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED==0){"不支持加密视频"}
                        val key=flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0
                        if(track==video && frames++==0)require(key && time==actual){"起始帧不可独立解码"}
                        val size=extractor.sampleSize
                        require(size in 1L..16L*1024*1024){"视频样本过大或无效"}
                        if(buffer.capacity()<size)buffer=ByteBuffer.allocateDirect(size.toInt())
                        buffer.clear()
                        val bytes=extractor.readSampleData(buffer,0)
                        check(bytes.toLong()==size){"视频样本读取失败"}
                        info.set(0,bytes,time-actual,if(key)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer.writeSampleData(tracks.getValue(track),buffer,info)
                    }
                    if(!extractor.advance())break
                }
                require(frames>0){"区间内没有视频帧"}
                muxer.stop()
            }finally{muxer.release()}
            return inspectVideo(target,verifyFrame=true)+" · 实际起点 ${actual/1000} ms"
        }finally{extractor.release()}
    }
}
