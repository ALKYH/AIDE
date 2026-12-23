package com.alky.aide

import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** Real platform codecs and renderer, synthetic content only. */
class WorkspaceMediaDeviceTest {
    private fun inTemp(test:(File)->Unit){
        val cache=InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val directory=Files.createTempDirectory(cache.toPath(),"aide-test-media-").toFile()
        try {test(directory)} finally {directory.deleteRecursively()}
    }

    @Test fun officePdfPagesAndThumbnails()=inTemp {dir->
        for(type in listOf("xlsx","docx")){
            val document=File(dir,"test.$type")
            OfficeAssets.create(document,type,"序号\t内容\n1\t山水 & <风景>")
            assertTrue("山水 & <风景>" in OfficeAssets.inspect(document,type))
        }
        val short=File(dir,"brief.pdf")
        assertEquals("PDF · 1 页",AndroidMedia.writePdf(short,"# 简报\n"+"校验\n".repeat(28),true))
        val long=File(dir,"long.pdf")
        assertTrue(runCatching {AndroidMedia.writePdf(long,"校验\n".repeat(100),true)}.isFailure)
        assertFalse(long.exists())
        val file=File(dir,"test.pdf")
        AndroidMedia.writePdf(file,"# 记录\n"+(1..80).joinToString("\n"){"$it  数据预览  sample"})
        assertTrue("PDF" in AndroidMedia.inspectPdf(file))
        val page=File(dir,"page.png")
        val png=AndroidMedia.render(file,page,"png",640,85,2,true,false)
        assertEquals(AndroidMedia.inspectImage(page),png)
        assertTrue(png.startsWith("image/png"))
        val thumbnail=File(dir,"small.jpg")
        val jpg=AndroidMedia.render(page,thumbnail,"jpg",240,80,0,false,false)
        assertEquals(AndroidMedia.inspectImage(thumbnail),jpg)
        assertTrue(jpg.startsWith("image/jpeg"))
        assertTrue("240" in AndroidMedia.inspectImage(thumbnail))
        val decoded=checkNotNull(BitmapFactory.decodeFile(thumbnail.path))
        try {
            assertEquals(240,decoded.height)
            assertTrue(decoded.width in 165..175)
            assertTrue((0 until decoded.width).any {x->(0 until decoded.height).any {y->decoded.getPixel(x,y) and 255<190}})
        }finally {decoded.recycle()}
    }

    @Test fun extractsFrameAndTrimsLocalAvc()=inTemp {dir->
        val source=File(dir,"source.mp4")
        val format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,160,120).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE,240000)
            setInteger(MediaFormat.KEY_FRAME_RATE,10)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        }
        val encoder=MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
        assumeNotNull(encoder)
        val codec=MediaCodec.createByCodecName(checkNotNull(encoder))
        val muxer=MediaMuxer(source.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info=MediaCodec.BufferInfo()
            var input=0
            var track=-1
            val deadline=SystemClock.elapsedRealtime()+15000
            while(true){
                check(SystemClock.elapsedRealtime()<deadline){"测试视频超时"}
                val index=if(input<=20)codec.dequeueInputBuffer(5000) else -1
                if(index>=0){
                    if(input<20){
                        val frame=ByteArray(160*120*3/2){if(it<160*120)(input*8+40).toByte() else 128.toByte()}
                        checkNotNull(codec.getInputBuffer(index)).put(frame)
                        codec.queueInputBuffer(index,0,frame.size,input*100000L,0)
                    }else codec.queueInputBuffer(index,0,0,input*100000L,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    input++
                }
                val output=codec.dequeueOutputBuffer(info,5000)
                if(output==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    track=muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                if(output>=0){
                    if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0)
                        muxer.writeSampleData(track,checkNotNull(codec.getOutputBuffer(output)),info)
                    codec.releaseOutputBuffer(output,false)
                    if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)break
                }
            }
            muxer.stop()
            codec.stop()
        }finally {codec.release();muxer.release()}
        val clip=File(dir,"clip.mp4")
        assertTrue("160" in AndroidMedia.inspectVideo(source))
        val receipt=AndroidMedia.clip(source,clip,"0-800")
        assertTrue(receipt,receipt.startsWith(AndroidMedia.inspectVideo(clip)))
        assertTrue(receipt,"160 × 120" in receipt && "800 ms" in receipt && "首帧可解码" in receipt)
        val thumbnail=File(dir,"cover.webp")
        val cover=AndroidMedia.render(clip,thumbnail,"webp",80,88,200,false,true)
        assertEquals("image/webp · 80 × 60",cover)
    }
}
