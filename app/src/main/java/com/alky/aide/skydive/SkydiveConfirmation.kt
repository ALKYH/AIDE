package com.alky.aide

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

internal fun decodeSkyImage(jpeg:String,boundsOnly:Boolean):Bitmap? {
    require(jpeg.length in 32..310000 && jpeg.startsWith("/9j/")){"调试帧格式错误"}
    val bytes=Base64.decode(jpeg,Base64.NO_WRAP)
    val options=BitmapFactory.Options().apply {inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
    require(options.outWidth==480 && options.outHeight==800 && options.outMimeType=="image/jpeg"){"调试帧尺寸错误"}
    return if(boundsOnly)null else requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
}

@Composable internal fun SkydiveConfirmation(prompt:SkyPrompt,decide:(Boolean)->Unit) {
    val image=remember(prompt.frame.id){runCatching {decodeSkyImage(prompt.frame.jpeg,false)?.asImageBitmap()}.getOrNull()}
    WorkspaceDialog(onDismissRequest={decide(false)},title="确认单步操作",avoidPip=true,text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text(prompt.detail)
            if(image!=null)Box(Modifier.align(Alignment.CenterHorizontally).height(252.dp).aspectRatio(.6f)){
                Image(image,"操作前的调试画面",Modifier.fillMaxSize())
                val coords=prompt.action.coordinates
                if(coords.isNotEmpty())Canvas(Modifier.matchParentSize()){
                    fun at(x:String,y:String)=Offset(size.width*coords.getValue(x)/479f,size.height*coords.getValue(y)/799f)
                    val start=at("x","y")
                    val red=Color(0xffd6274e)
                    if("endX" in coords) {
                        val end=at("endX","endY")
                        drawLine(Color.White,start,end,5.dp.toPx())
                        drawLine(red,start,end,3.dp.toPx())
                        drawCircle(red,5.dp.toPx(),end)
                    }
                    drawCircle(Color.White,8.dp.toPx(),start,style=Stroke(4.dp.toPx()))
                    drawCircle(red,8.dp.toPx(),start,style=Stroke(2.dp.toPx()))
                }
            }
            Text(if(image!=null)"仅执行这一步，随后将新画面发给模型复查。" else "无法显示调试画面，请停止并重新观察。",
                style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={WorkbenchButton({decide(true)},enabled=image!=null){Text("执行一次")}},
    dismissButton={WorkbenchButton({decide(false)}){Text("停止")}})
}

@Composable internal fun SkydivePreview(frame:SkyFrame,close:()->Unit) {
    val image=remember(frame.id){runCatching {decodeSkyImage(frame.jpeg,false)?.asImageBitmap()}.getOrNull()}
    WorkspaceDialog(onDismissRequest=close,title="本机预览",avoidPip=true,text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(image!=null)Image(image,"调试应用画面",Modifier.align(Alignment.CenterHorizontally).height(320.dp).aspectRatio(.6f))
            Text(if(image!=null)"480 × 800 · 仅此窗口，未发送给模型" else "画面无效")
        }
    },confirmButton={WorkbenchButton(close){Text("关闭预览")}})
}
