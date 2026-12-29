package com.alky.aide

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class OutputPreviewTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()

    private fun project(type:String="web",run:(Workspace)->Unit){
        val context=instrumentation.targetContext
        val id=UUID.randomUUID().toString()
        context.getSharedPreferences(projectPrefs(id),0).edit().putString("projectType",type).commit()
        val ws=Workspace(context,id)
        try {run(ws)} finally {
            ws.root.deleteRecursively()
            privateProjectDir(context,id).deleteRecursively()
            context.deleteSharedPreferences(projectPrefs(id))
            WorkspaceStorage.prefs(context).edit().remove("root.$id").remove("mode.$id").remove("opened.$id").commit()
        }
    }

    @Test fun generalWorkspaceStaysEmptyAndTemplatesAreSeededOnce(){
        project("general"){ws->
            assertTrue(ws.names().isEmpty())
            ws.write("计划.md","hello")
            assertEquals(listOf("计划.md"),Workspace(ws.context,ws.projectId).names())
        }
        project("web"){ws->
            assertTrue(ws.file("index.html").isFile)
            assertTrue(ws.file("style.css").delete())
            ws.write("index.html","edited")
            val reopened=Workspace(ws.context,ws.projectId)
            assertEquals("edited",reopened.readSource("index.html"))
            assertFalse(reopened.file("style.css").exists())
        }
    }

    @Test fun localResourcesUseAnIsolatedOrigin()=project {ws->
        ws.write("main.js","throw new Error('must never run')")
        ws.write(".ssh/source.css","body{color:blue}")
        ws.write("other.html","<p>Another document</p>")
        val html=HtmlPreview(ws,"目录/我的 页面.html","<p>OK</p>")
        val root="https://"+html.entry.host
        val entry=html.asset(html.entry)
        assertEquals("<p>OK</p>",entry.data.bufferedReader().use {it.readText()})
        assertTrue(entry.responseHeaders?.get("Content-Security-Policy").orEmpty().contains("script-src 'none'"))
        assertEquals(200,html.asset(Uri.parse("$root/style.css?v=2")).also {it.data.close()}.statusCode)
        for(url in listOf("file:///index.html","content://local/style.css","https://example.org/style.css",
            "$root/main.js","$root/other.html","$root/.ssh/source.css",
            "$root/%2e%2e/style.css","$root/.git/index.html","$root/config.properties","$root/not-found.css")){
            assertEquals(url,403,html.asset(Uri.parse(url)).statusCode)
        }
    }

    @Test fun constraintsAndIncludesUseNativeViews()=project {ws->
        ws.write("res/values/strings.xml","""<resources><string name="label">布局预览</string></resources>""")
        ws.write("res/layout/title.xml","""<TextView xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="wrap_content" android:layout_height="wrap_content" android:text="@string/label"/>""")
        val source="""<androidx.constraintlayout.widget.ConstraintLayout
             xmlns:android="http://schemas.android.com/apk/res/android" xmlns:app="http://schemas.android.com/apk/res-auto"
             android:layout_width="match_parent" android:layout_height="match_parent">
             <include layout="@layout/title" app:layout_constraintTop_toTopOf="parent"
                 app:layout_constraintStart_toStartOf="parent" app:layout_constraintEnd_toEndOf="parent"/>
             </androidx.constraintlayout.widget.ConstraintLayout>"""
        val doc=readLayoutPreview(ws,"res/layout/main.xml",source)
        instrumentation.runOnMainSync {
            val view=doc.create(ws.context){fail(it)} as ViewGroup
            val spec=View.MeasureSpec.makeMeasureSpec(900,View.MeasureSpec.EXACTLY)
            view.measure(spec,spec)
            view.layout(0,0,900,900)
            val label=(view.getChildAt(0) as ViewGroup).getChildAt(0) as TextView
            assertEquals("布局预览",label.text.toString())
            assertTrue(kotlin.math.abs(label.left+label.right-900)<=2)
        }
    }

    @Test fun nightThemeAndCustomWidgetsResolveBeforeInflation()=project {ws->
        ws.write("app/src/main/AndroidManifest.xml","""<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:theme="@style/App"/></manifest>""")
        val dir="app/src/main/res"
        ws.write("$dir/values/theme.xml","""<resources>
            <style name="Base"><item name="android:textColorPrimary">@color/ink</item></style>
            <style name="App" parent="Base"><item name="colorBackground">#F2F2F2</item></style>
            <style name="Title"><item name="android:padding">@dimen/pad</item></style>
            <style name="Title.Large"><item name="android:textSize">23sp</item></style>
            <dimen name="pad">9px</dimen><color name="ink">#202020</color>
            <string name="title">设计预览</string></resources>""")
        ws.write("$dir/values-night/colors.xml","""<resources><color name="ink">#F0F0F0</color></resources>""")
        ws.write("$dir/drawable/pill.xml","""<shape xmlns:android="http://schemas.android.com/apk/res/android">
            <solid android:color="?attr/colorBackground"/><corners android:radius="12dp"/></shape>""")
        ws.write("app/src/main/java/demo/Badge.kt","class Badge(context: Context) : TextView(context)")
        val source="""<demo.Badge xmlns:android="http://schemas.android.com/apk/res/android" style="@style/Title.Large"
            android:background="@drawable/pill" android:text="@string/title"/>"""
        for(dark in listOf(false,true)){
            val doc=readLayoutPreview(ws,"$dir/layout/main.xml",source,dark)
            instrumentation.runOnMainSync {
                val label=(doc.create(ws.context){fail(it)} as ViewGroup).getChildAt(0) as TextView
                assertEquals("设计预览",label.text.toString())
                assertEquals(if(dark)0xfff0f0f0.toInt() else 0xff202020.toInt(),label.currentTextColor)
                assertEquals(9,label.paddingLeft)
                assertTrue(label.background is android.graphics.drawable.GradientDrawable)
                assertNull(label.hint)
            }
        }
    }

    @Test fun customCompoundWidgetAndUnknownViewKeepSiblings()=project {ws->
        ws.write("java/demo/Panel.java","class Panel extends LinearLayout { void init(){ inflate(context,R.layout.content,this); }}")
        ws.write("res/layout/content.xml","""<merge><TextView text="嵌套标题"/></merge>""")
        val source="""<LinearLayout><demo.Panel/><demo.Unknown/><TextView text="结尾"/></LinearLayout>"""
        val doc=readLayoutPreview(ws,"res/layout/main.xml",source)
        instrumentation.runOnMainSync {
            val group=(doc.create(ws.context){fail(it)} as ViewGroup).getChildAt(0) as ViewGroup
            assertEquals(3,group.childCount)
            assertEquals("嵌套标题",((group.getChildAt(0) as android.widget.LinearLayout).getChildAt(0) as TextView).text.toString())
            assertTrue("Unknown" in (group.getChildAt(1) as TextView).hint)
            assertEquals("结尾",(group.getChildAt(2) as TextView).text.toString())
        }
    }

    @Test fun recursiveOrInvalidXmlIsRejected()=project {ws->
        for(source in listOf("<include layout=\"@layout/main\"/>","<!DOCTYPE view><View/>","<LinearLayout>","<View/><View/>")){
            assertTrue(source,runCatching {readLayoutPreview(ws,"res/layout/main.xml",source)}.isFailure)
        }
    }
}
