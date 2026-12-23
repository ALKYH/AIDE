package com.alky.aide

import android.content.res.XmlResourceParser
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.lang.reflect.Proxy
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class InspectApkTest {
    @get:Rule val tmp=TemporaryFolder()
    private fun path(value:Any)=ApkInspection.path(JSONObject().put("path",value))
    @Test fun onlyExplicitLocalApksOrCurrentArtifact(){
        assertEquals("",path(""))
        assertEquals("out/debug.apk",path("out/debug.apk"))
        for(value in listOf("/sdcard/target.apk","../escape.apk","target.jar",".git/test.apk","nested/./x.apk",
            "https://host/target.apk","content://item/base.apk","..\\x.apk","dir//x.apk","x\n.apk",12))
            assertTrue(value.toString(),runCatching {path(value)}.isFailure)
        assertTrue(runCatching {ApkInspection.path(JSONObject().put("path","x.apk").put("installed","demo"))}.isFailure)
        val root=tmp.newFolder("project")
        val current=File(root,"debug.apk").apply {writeText("sample")}
        val outside=tmp.newFile("outside.apk").apply {writeText("other")}
        assertEquals(current.canonicalFile,ApkInspection.checkFile(root,"debug.apk",current))
        assertTrue(runCatching {ApkInspection.checkFile(root,"debug.apk",outside)}.isFailure)
        assertTrue(runCatching {ApkInspection.checkFile(root,"alias.apk",current)}.isFailure)
    }

    private fun archive(vararg names:String):File=tmp.newFile().also {file->
        ZipOutputStream(file.outputStream()).use {out->
            for(name in names){
                out.putNextEntry(ZipEntry(name))
                out.write("not executable".toByteArray())
                out.closeEntry()
            }
        }
    }
    @Test fun inspectsOnlyNamesOfResourcesAndSkipsInvalidDex(){
        val apk=archive("AndroidManifest.xml","classes.dex","classes2.dex","assets/text.html","lib/x86_64/libexample.so",
            "res/layout/page.xml","resources.arsc")
        val info=ApkInspection.inventory(apk)
        assertTrue("DEX 2" in info && "x86_64" in info)
        assertTrue("资源 1" in info && "assets 1" in info && "resources.arsc true" in info)
        assertTrue("res/layout/page.xml" in info && "assets/text.html" in info)
        assertFalse("not executable" in info)
        assertTrue("未解析 2 个 DEX" in info)
        assertTrue(runCatching {ApkInspection.inventory(archive("classes.dex"))}.isFailure)
        assertTrue(runCatching {ApkInspection.inventory(archive("AndroidManifest.xml","res/../other"))}.isFailure)
    }
    @Test fun projectPreviewContainsReadableClassDescriptors(){
        val binary=listOf(File("build/generated/preview-runtime/runtime.bin"),File("app/build/generated/preview-runtime/runtime.bin"))
            .firstOrNull {it.isFile} ?: error("缺少 preBuild 生成的预览 APK")
        val info=ApkInspection.inventory(binary)
        assertTrue(info,"未解析 0 个 DEX" in info)
        assertTrue(info,info.substringAfterLast("个 DEX）").trim() !in setOf("","无"))
    }
    @Test fun launcherRequiresMainAndLauncherInsideTheSameFilter(){
        val events=listOf(
            "activity" to "Split","intent-filter" to null,"action" to "android.intent.action.MAIN",
            "/intent-filter" to null,"intent-filter" to null,"category" to "android.intent.category.LAUNCHER",
            "/intent-filter" to null,"/activity" to null,
            "activity-alias" to "Real","intent-filter" to null,"category" to "android.intent.category.LAUNCHER",
            "action" to "android.intent.action.MAIN","/intent-filter" to null,"/activity-alias" to null
        )
        var index=-1
        fun event()=if(index>=events.size)XmlPullParser.END_DOCUMENT else if(events[index].first.startsWith('/'))
            XmlPullParser.END_TAG else XmlPullParser.START_TAG
        val parser=Proxy.newProxyInstance(javaClass.classLoader,arrayOf(XmlResourceParser::class.java)){_,method,_->
            when(method.name){
                "next"->{index++;event()}
                "getEventType"->event()
                "getName"->events[index].first.trimStart('/')
                "getAttributeValue"->events[index].second
                else->error(method.name)
            }
        } as XmlResourceParser
        assertEquals(listOf("Real"),ApkInspection.launchers(parser))
    }
}
