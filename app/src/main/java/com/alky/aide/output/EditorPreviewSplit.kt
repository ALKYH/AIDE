package com.alky.aide

import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*

@Composable internal fun EditorPreviewSplit(
    ws:Workspace,path:String,source:String,revision:Int,enabled:Boolean,state:OutputState,backEnabled:Boolean,
    close:()->Unit,expand:()->Unit,editor:@Composable ColumnScope.()->Unit
){
    var ratio by rememberSaveable {mutableFloatStateOf(.51f)}
    rememberBackPreview(enabled && backEnabled){close()}
    BoxWithConstraints(Modifier.fillMaxSize()){
        val horizontal=maxWidth>=600.dp || (maxWidth>maxHeight && maxWidth>=480.dp)
        val extent=if(horizontal)maxWidth else maxHeight
        val gap=20.dp
        val available=(extent-gap).coerceAtLeast(0.dp)
        val pixels=with(LocalDensity.current){available.toPx().coerceAtLeast(1f)}
        val first=available*ratio
        val second=available-first
        fun pane(size:androidx.compose.ui.unit.Dp)=if(horizontal)Modifier.width(size).fillMaxHeight() else Modifier.height(size).fillMaxWidth()
        Column(if(enabled)pane(first) else Modifier.fillMaxSize(),content=editor)
        if(enabled){
            val handle=if(horizontal)Modifier.padding(start=first).width(gap).fillMaxHeight()
                else Modifier.padding(top=first).height(gap).fillMaxWidth()
            Box(handle.draggable(rememberDraggableState {delta->ratio=(ratio+delta/pixels).coerceIn(.28f,.72f)},
                if(horizontal)Orientation.Horizontal else Orientation.Vertical).semantics {
                    contentDescription="调整分屏比例"
                    setProgress {ratio=it.coerceIn(.28f,.72f);true}
                    progressBarRangeInfo=ProgressBarRangeInfo(ratio,.28f.. .72f)
                },contentAlignment=Alignment.Center){
                Spacer((if(horizontal)Modifier.size(4.dp,38.dp) else Modifier.size(38.dp,4.dp))
                    .background(MaterialTheme.colorScheme.outlineVariant,CircleShape))
            }
            val kind=previewKind(path) ?: return@BoxWithConstraints
            val dark=state.dark ?: isSystemInDarkTheme()
            Column(pane(second).align(Alignment.BottomEnd)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text("实时预览",Modifier.weight(1f).padding(start=8.dp),style=MaterialTheme.typography.labelLarge,
                        color=MaterialTheme.colorScheme.primary,maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(kind==PreviewKind.Layout)ActionIcon(if(dark)"sun" else "moon",if(dark)"切换浅色主题" else "切换深色主题"){state.dark=!dark}
                    ActionIcon("expand","全屏预览",onClick=expand)
                    ActionIcon("close","关闭分屏",onClick=close)
                }
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp))){
                    key(ws,path){PreviewContent(ws,path,kind,dark,source,revision,close)}
                }
            }
        }
    }
}

@Composable internal fun PreviewContent(ws:Workspace,file:String,kind:PreviewKind,night:Boolean?,
    buffer:String?=null,revision:Int=0,edit:()->Unit){
    val dark=kind==PreviewKind.Layout && (night ?: isSystemInDarkTheme())
    var error by remember {mutableStateOf<String?>(null)}
    var document by remember {mutableStateOf<PreviewDocument?>(null)}
    var invalid by remember {mutableStateOf<PreviewDocument?>(null)}
    val live=buffer!=null
    LaunchedEffect(ws,file,buffer,dark,revision){
        if(live && document!=null)delay(320)
        try{
            val next=withContext(Dispatchers.IO){
                val source=buffer ?: ws.readSource(file)
                if(kind==PreviewKind.HTML)HtmlPreview(ws,file,source) else readLayoutPreview(ws,file,source,dark)
            }
            document=next
            invalid=null
            error=null
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage ?: "文件读取失败"}
    }
    val ready=document
    val visible=ready!=null && ready!==invalid
    if(visible && ready!=null){
        fun failed(message:String){if(document===ready){error=message;invalid=ready}}
        key(if(kind==PreviewKind.HTML)file else ready){
            AndroidView(modifier=Modifier.fillMaxSize(),factory={context->
                try{ready.create(context,::failed)}
                catch(e:Exception){failed(e.localizedMessage ?: "渲染失败");android.view.View(context)}
            },onRelease={v->if(v is WebView)v.destroy()},update={v->
                if(v is WebView && ready is HtmlPreview && v.tag!==ready)ready.load(v,::failed)
            })
        }
    }else if(error==null)Box(Modifier.fillMaxSize()){CircularProgressIndicator(Modifier.align(Alignment.Center))}
    error?.let {message->
        if(live)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.BottomStart){
            Text((if(visible)"保留上次预览 · " else "暂无法预览 · ")+message,Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.errorContainer).padding(10.dp),maxLines=2,
                color=MaterialTheme.colorScheme.onErrorContainer,style=MaterialTheme.typography.labelMedium,overflow=TextOverflow.Ellipsis)
        }else PreviewHint("无法预览",message,"编辑文件",edit)
    }
}
