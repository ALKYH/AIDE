package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class PreviewSelectionTest {
    @Test fun candidateTypesExcludeAndroidMetadata(){
        assertEquals(PreviewKind.HTML,previewKind("web/示例.HTM"))
        assertEquals(PreviewKind.Layout,previewKind("app/src/main/res/layout-land/activity_main.xml"))
        assertEquals(PreviewKind.Layout,previewKind("page.xml"))
        listOf("src/main/AndroidManifest.xml","res/drawable/bg.xml","app/res/values/strings.xml","a.js","icon.png","pom.xml","app/lint.xml")
            .forEach {assertNull(previewKind(it))}
    }
    @Test fun webResourcesAreRestricted(){
        assertEquals("text/css",webAssetType("css/base.css"))
        assertNull(webAssetType("main.js"))
        assertNull(webAssetType("src/MAIN.JS"))
        listOf("private.properties","agent.json",".env","signing.jks","code.kt").forEach {assertNull(webAssetType(it))}
    }
}
