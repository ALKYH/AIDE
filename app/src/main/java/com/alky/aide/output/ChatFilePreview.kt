package com.alky.aide

import android.view.View
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal enum class PreviewKind(val title:String){ HTML("HTML"), Layout("Android XML") }

internal fun previewKind(path:String):PreviewKind? {
    val file=path.substringAfterLast('/')
    return when(file.substringAfterLast('.',"").lowercase()){
        "html","htm" -> PreviewKind.HTML
        "xml" -> {
            val dir=path.substringBeforeLast('/',"")
            val resource=dir.substringAfterLast('/').substringBefore('-')
            if(file in setOf("AndroidManifest.xml","pom.xml","lint.xml") || (dir.substringBeforeLast('/',"").substringAfterLast('/')=="res" && resource!="layout"))null
            else PreviewKind.Layout
        }
        else -> null
    }
}

// The caller has obtained permission for the entry file. Never use that
// permission for an implicit reference to a second file or a symlink.
internal class PreviewFiles(private val ws:Workspace){
    private val policy=ToolReviewPolicy.decode(ws.context.getSharedPreferences("studio",0)
        .getString(ToolReviewPolicy.key,"").orEmpty())
    private val implicit=policy.mode!=ReviewMode.Strict &&
        (policy.tools["read_file"] ?: ToolRule.Default)==ToolRule.Default
    fun resource(path:String):File? {
        if(!implicit || !policy.allowsBulkRead(path))return null
        return runCatching {ws.file(path).takeIf {it==File(ws.root.canonicalFile,path)}}.getOrNull()
    }
}

@Composable internal fun ChatFilePreview(ws:Workspace,path:String,close:()->Unit){
    val kind=previewKind(path)
    val night=MaterialTheme.colorScheme.surface.luminance()<.45f && kind==PreviewKind.Layout
    var document by remember(ws,path,night){mutableStateOf<PreviewDocument?>(null)}
    var error by remember(ws,path,night){mutableStateOf<String?>(null)}
    LaunchedEffect(ws,path,night){
        try{
            document=withContext(Dispatchers.IO){
                require(!ws.isDeviceProject && ws.file(path)==File(ws.root.canonicalFile,path)){"请选择项目内的文件"}
                val source=ws.readSource(path)
                when(kind){
                    PreviewKind.HTML->HtmlPreview(ws,path,source)
                    PreviewKind.Layout->readLayoutPreview(ws,path,source,night)
                    null->throw IllegalArgumentException("仅支持 HTML 和 Android 布局 XML")
                }
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.localizedMessage ?: "无法读取文件"}
    }
    val height=(LocalWindowInfo.current.containerDpSize.height*.58f).coerceAtMost(680.dp)
    WorkspaceDialog(close,"静态预览",text={
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text(path,style=workspaceBody(),maxLines=2,overflow=TextOverflow.Ellipsis)
            Box(Modifier.fillMaxWidth().height(height).clip(workspaceShape()).background(workspacePaper()),
                contentAlignment=Alignment.Center){
                val current=document
                val failure=error
                when{
                    failure!=null->WorkspaceEmpty("code","无法预览",failure.take(160))
                    current==null->top.yukonga.miuix.kmp.basic.LinearProgressIndicator(Modifier.fillMaxWidth(.5f))
                    else->key(current){
                        AndroidView(modifier=Modifier.fillMaxSize(),factory={context->
                            try{current.create(context){if(document===current)error=it}}
                            catch(e:Exception){error=e.localizedMessage ?: "渲染失败";View(context)}
                        },onRelease={view->if(view is WebView)view.destroy()})
                    }
                }
            }
            Text(if(kind==PreviewKind.HTML)"仅显示本地内容，已禁用脚本和网络" else "仅模拟布局，不运行项目代码",
                style=workspaceMeta(),color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    },confirmButton={WorkbenchButton(close){Text("关闭")}})
}
