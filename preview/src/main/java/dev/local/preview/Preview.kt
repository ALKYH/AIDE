package dev.local.preview

import android.app.Activity
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient

class Preview : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val nativeScreen = try { Class.forName("dev.local.preview.Screen") } catch (_: ClassNotFoundException) { null }
        if (nativeScreen != null) {
            nativeScreen.getMethod("render", Activity::class.java).invoke(null, this)
            return
        }
        val page = WebView(this)
        setContentView(page)
        page.webViewClient = WebViewClient()
        page.settings.javaScriptEnabled = true
        page.settings.allowContentAccess = false
        page.loadUrl("file:///android_asset/index.html")
        page.setOnApplyWindowInsetsListener { v, inset ->
            v.setPadding(inset.systemWindowInsetLeft, inset.systemWindowInsetTop, inset.systemWindowInsetRight, inset.systemWindowInsetBottom)
            inset
        }
    }
}
