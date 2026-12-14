package com.alky.aide

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.View
import android.webkit.*
import java.io.ByteArrayInputStream
import java.util.UUID

internal fun interface PreviewDocument {
    fun create(context:Context,fail:(String)->Unit):View
}

internal fun webAssetType(path:String)=when(path.substringAfterLast('.',"").lowercase()){
    "html","htm" -> "text/html"
    "css" -> "text/css"
    "js","mjs" -> "text/javascript"
    "png","gif","webp","avif" -> "image/"+path.substringAfterLast('.').lowercase()
    "jpg","jpeg" -> "image/jpeg"
    "svg" -> "image/svg+xml"
    "ico" -> "image/x-icon"
    "woff","woff2","otf","ttf" -> "font/"+path.substringAfterLast('.').lowercase()
    else -> null
}

internal class HtmlPreview(private val ws:Workspace,private val file:String,private val source:String):PreviewDocument {
    private val host="p-"+UUID.randomUUID()+".invalid"
    internal val entry:Uri=Uri.Builder().scheme("https").authority(host).path("/$file").build()
    private val policy="default-src 'none'; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; "+
        "img-src 'self' data:; font-src 'self' data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; worker-src 'none'"

    private fun path(uri:Uri):String? {
        if(uri.scheme!="https" || uri.encodedAuthority!=host)return null
        val name=uri.path?.removePrefix("/") ?: return null
        return name.takeIf { it.length in 1..512 && it.none { ch->ch.isISOControl() || ch=='\\' } &&
            it.split('/').none { part->part.isBlank() || part=="." || part==".." || part.equals(".git",true) } }
    }

    internal fun asset(uri:Uri):WebResourceResponse {
        fun blocked()=WebResourceResponse("text/plain","utf-8",403,"Blocked",emptyMap(),ByteArrayInputStream(byteArrayOf()))
        val name=path(uri) ?: return blocked()
        val type=webAssetType(name) ?: return blocked()
        val stream=if(name==file)source.byteInputStream() else try{
            val f=ws.file(name)
            if(!f.isFile || f.length()>12L*1024*1024 || f!=java.io.File(ws.root.canonicalFile,name))return blocked()
            f.inputStream()
        }catch(_:Exception){return blocked()}
        return WebResourceResponse(type,if(type.startsWith("text/"))"utf-8" else null,200,"OK",
            mapOf("Content-Security-Policy" to policy,"Cache-Control" to "no-store","X-Content-Type-Options" to "nosniff"),stream)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun create(context:Context,fail:(String)->Unit):WebView=WebView(context).apply {
        settings.apply {
            allowContentAccess=false
            allowFileAccess=false
            blockNetworkLoads=true
            cacheMode=WebSettings.LOAD_NO_CACHE
            mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically=false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            domStorageEnabled=false
            // The built-in starter uses inline click handlers. No JS bridge is exposed.
            javaScriptEnabled=true
            builtInZoomControls=true
            displayZoomControls=false
        }
        importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        load(this,fail)
    }

    fun load(web:WebView,fail:(String)->Unit)=with(web){
        val previousY=scrollY
        tag=this@HtmlPreview
        webViewClient=object:WebViewClient(){
            override fun onPageFinished(view:WebView,url:String){
                if(previousY>0 && url==entry.toString())view.post {if(view.tag===this@HtmlPreview)view.scrollTo(0,previousY)}
            }
            override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest)=asset(request.url)
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest)=
                request.method!="GET" || path(request.url)!=file
            override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                fail("网页渲染进程已退出，请刷新预览")
                return true
            }
            override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError){
                if(request.isForMainFrame && request.url==entry)fail("网页加载失败："+error.description)
            }
        }
        loadUrl(entry.toString())
    }
}
