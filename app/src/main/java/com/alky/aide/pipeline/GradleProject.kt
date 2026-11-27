package com.alky.aide

import android.content.Context
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class GradleProfile(val sdk:String,val gradle:String,val applicationId:String,val minApi:Int=29,
    val targetApi:Int=sdk.substringBefore('.').toInt(),val versionCode:Int=1,val versionName:String="1.0",val appLabel:String="作品预览") {
    init {
        require(sdk in listOf("36", "37.2")) { "请选择已支持的 SDK" }
        require(appLabel.isNotBlank() && appLabel.length<=80 && appLabel.none { it.isISOControl() }) { "应用名称需要 1 至 80 个字符" }
        require(minApi in 24..targetApi && targetApi<=sdk.substringBefore('.').toInt()) { "需要满足 24 ≤ 最低 API ≤ 目标 API ≤ 编译 API" }
        require(versionCode in 1..2100000000 && versionName.matches(Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}"))) { "版本号或版本名称无效" }
        require(gradle.matches(Regex("9[.]7([.][0-9]+)?"))) { "当前插件需要 Gradle 9.7.x" }
        require(applicationId.matches(Regex("[a-z][a-z0-9_]*(?:[.][a-z][a-z0-9_]*)+"))) { "请填写有效的应用 ID，例如 dev.local.myapp" }
    }
}

const val kotlinEntry = "dev/local/preview/Preview.kt"

fun Workspace.exportGradle(profile: GradleProfile, stream: OutputStream) {
    ZipOutputStream(stream.buffered()).use { zip ->
        fun entry(path: String, content: ByteArray) {
            zip.putNextEntry(ZipEntry(path))
            zip.write(content)
            zip.closeEntry()
        }
        writeGradleTemplate(context,profile,file(kotlinEntry).isFile,::entry)
        for (path in names()) {
            val destination = when {
                path == "Preview.java" -> "app/src/main/java/dev/local/preview/Screen.java"
                path.endsWith(".kt") || path.endsWith(".java") -> "app/src/main/java/$path"
                else -> "app/src/main/assets/$path"
            }
            entry(destination, file(path).readBytes())
        }
    }
}

internal fun writeGradleTemplate(context:Context,profile:GradleProfile,hasKotlinEntry:Boolean,entry:(String,ByteArray)->Unit) {
        fun text(path: String, content: String) = entry(path, content.toByteArray())
        text(".pocket-sdk", profile.sdk)
        context.assets.open("build-phone.sh").use { entry("build-phone.sh",it.readBytes()) }
        val kit = listOf("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar",
            "app/src/main/AndroidManifest.xml", "app/src/main/java/dev/local/preview/Preview.kt")
        for (path in kit) {
            if (path == "app/src/main/java/$kotlinEntry" && hasKotlinEntry) continue
            context.assets.open("project-kit/$path").use { input ->
                if(path=="app/src/main/AndroidManifest.xml") {
                    text(path,input.bufferedReader().readText().replace("android:label=\"作品预览\"","android:label=\"@string/pocket_app_name\""))
                } else entry(path,input.readBytes())
            }
        }
        val label=android.text.TextUtils.htmlEncode(profile.appLabel.replace("\\","\\\\").replace("\"","\\\""))
        text("app/src/main/res/values/pocket.xml","<resources><string name=\"pocket_app_name\" formatted=\"false\">\""+label+"\"</string></resources>")
        text("settings.gradle.kts", """
            pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
            dependencyResolutionManagement { repositories { google(); mavenCentral() } }
            rootProject.name = "AIDEProject"
            include(":app")
        """.trimIndent())
        val compile = if (profile.sdk == "36") "compileSdk = 36" else "compileSdk { version = release(37) { minorApiLevel = 2 } }"
        text("app/build.gradle.kts", """
            plugins { id("com.android.application") version "9.5.3" }
            android {
                namespace = "dev.local.preview"
                $compile
                defaultConfig {
                    applicationId = "${profile.applicationId}"
                    minSdk = ${profile.minApi}
                    targetSdk = ${profile.targetApi}
                    versionCode = ${profile.versionCode}
                    versionName = "${profile.versionName}"
                }
            }
        """.trimIndent())
        text("gradle/wrapper/gradle-wrapper.properties", """
            distributionUrl=https\://services.gradle.org/distributions/gradle-${profile.gradle}-bin.zip
            distributionBase=GRADLE_USER_HOME
            distributionPath=wrapper/dists
            zipStoreBase=GRADLE_USER_HOME
            zipStorePath=wrapper/dists
            validateDistributionUrl=true
        """.trimIndent())
        text("gradle.properties", "org.gradle.jvmargs=-Xmx1400m -Dfile.encoding=UTF-8\norg.gradle.workers.max=2\nandroid.useAndroidX=true\n")
}
