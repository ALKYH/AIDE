package com.alky.aide

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkRebuildTest {
    @Test fun listsResourcesAndEveryStandardDexFolder() {
        for (path in listOf("AndroidManifest.xml","res/values-zh/strings.xml","assets/site/main.js",
            "smali/com/example/Main.smali","smali_classes12/com/example/Other.smali"))
            assertTrue(path, editableApkPath(path))
    }

    @Test fun excludesMetadataBinaryAndEscapingPaths() {
        for (path in listOf("apktool.yml","original/AndroidManifest.xml","res/drawable/icon.png",
            "/assets/index.html","assets/../index.html","assets//file.txt","smali_classesX/Main.smali"))
            assertFalse(path, editableApkPath(path))
    }
}
