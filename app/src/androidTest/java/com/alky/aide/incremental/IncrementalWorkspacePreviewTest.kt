package com.alky.aide

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.jgit.diff.HistogramDiff
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import java.io.File

// Interactive design study. Only temporary fixture data, no production route.
private const val document="Documents/reader.ini"
private const val project="夜读方案"
private val locations=mapOf("Documents" to "文档","Download" to "下载","Private" to "应用私有目录")
private data class Demo(val feed:List<ProbeJournal.Entry>,val source:Map<String,List<String>>,
    val owners:Map<String,List<String>>,val diffs:Map<Long,List<String>>,val locations:Map<String,List<String>>)
private fun ProbeJournal.demo(space:ProbeSpace):Demo {
    val entries=recent(project)
    val paths=entries.map {it.path}.distinct()
    val diffs=changes(project).associate {event->
        val a=RawText(event.before.orEmpty().toByteArray())
        val b=RawText(event.after.orEmpty().toByteArray())
        event.id to buildList {
            for(h in HistogramDiff().diff(RawTextComparator.DEFAULT,a,b)){
                for(i in h.beginA until h.endA)add("−  "+a.getString(i))
                for(i in h.beginB until h.endB)add("+  "+b.getString(i))
            }
        }
    }
    return Demo(entries,paths.associateWith {read(it)!!.trimEnd().lines()},paths.associateWith {blame(it)},diffs,
        space.roots.mapValues {(_,dir)->dir.list().orEmpty().sorted()})
}

private val colors @Composable get()=MaterialTheme.colorScheme
@Composable private fun Label(title:String,detail:String){
    Column(Modifier.padding(start=6.dp,top=12.dp,bottom=4.dp)){
        Text(title,fontSize=21.sp,fontWeight=FontWeight.Bold,color=colors.onSurface)
        Text(detail,fontSize=12.sp,color=colors.onSurfaceVariant)
    }
}
@Composable private fun Entry(icon:String,title:String,detail:String,mark:String="",open:(()->Unit)?=null){
    val action=if(open==null)Modifier else Modifier.clickable(onClick=open)
    Row(Modifier.fillMaxWidth().then(action).heightIn(min=59.dp).padding(horizontal=15.dp,vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)){
        Box(Modifier.size(35.dp).background(colors.primary.copy(alpha=.085f),RoundedCornerShape(11.dp)),
            contentAlignment=Alignment.Center){Glyph(icon,19,tint=colors.primary)}
        Column(Modifier.weight(1f)){
            Text(title,fontWeight=FontWeight.Medium,fontSize=15.sp,maxLines=1)
            Text(detail,fontSize=12.sp,color=colors.onSurfaceVariant,maxLines=1)
        }
        if(mark.isNotBlank())Text(mark,color=colors.primary,fontSize=13.sp,fontWeight=FontWeight.Bold)
    }
}

@Composable private fun DemoScreen(initial:Demo,restore:suspend ()->Demo){
    var mode by remember {mutableIntStateOf(0)}
    var choose by remember {mutableStateOf(false)}
    var tab by remember {mutableIntStateOf(0)}
    var location by remember {mutableStateOf<String?>(null)}
    var selected by remember {mutableStateOf<ProbeJournal.Entry?>(null)}
    val detail=selected!=null
    var data by remember {mutableStateOf(initial)}
    var working by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val modes=listOf("文件夹","项目增量")
    val latest=data.feed.distinctBy {it.path}
    GlassNavigationLayout(1,{}){
        Column(Modifier.fillMaxSize().padding(horizontal=WorkbenchGutter).padding(bottom=LocalDockInset.current),
            verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            Box(Modifier.fillMaxWidth().height(62.dp)){
                if(detail || location!=null)Box(Modifier.align(Alignment.CenterStart)){
                    ActionIcon("back","返回上一级"){if(detail)selected=null else location=null}
                }
                Row(Modifier.align(Alignment.Center).clip(RoundedCornerShape(24.dp))
                    .clickable {choose=!choose}.padding(horizontal=12.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(project,fontSize=18.sp,fontWeight=FontWeight.Bold)
                    Text(modes[mode],Modifier.background(colors.primary.copy(alpha=.09f),RoundedCornerShape(14.dp))
                        .padding(horizontal=9.dp,vertical=3.dp),color=colors.primary,fontSize=12.sp)
                    Glyph(if(choose)"up" else "down",16)
                }
            }
            AnimatedVisibility(choose){
                TabRowWithContour(modes,mode,onTabSelected={mode=it;choose=false;tab=0;selected=null;location=null},
                    modifier=Modifier.fillMaxWidth(),height=42.dp)
            }
            if(!detail)TabRowWithContour(listOf("文件","Git"),tab,onTabSelected={tab=it;location=null},
                modifier=Modifier.fillMaxWidth(),height=42.dp)
            val screen=when {
                mode==0->"folder"
                detail->"blame"
                tab==1->"changes"
                else->location ?: "device"
            }
            Crossfade(screen to selected,Modifier.weight(1f),label="工作区视图"){(page,event)->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(10.dp)){
                    when(page){
                        "folder"->{
                            Label("项目文件","当前目录 · 夜读方案")
                            GroupCard {Entry("files","src","项目目录");Entry("file","README.md","说明文档")}
                        }
                        "device"->{
                            Label("设备文件","浏览和打开文件不会将它们加入项目")
                            GroupCard {
                                locations.forEach {(id,title)->
                                    Entry(if(id=="Private")"lock" else "files",title,if(id=="Private")"AIDE" else "内部存储 / $id",
                                        "›"){location=id}
                                }
                            }
                            Label("最近修改","仅显示当前项目主动改动的文件")
                            GroupCard {for(e in latest)Entry("file",e.path.substringAfter('/'),
                                locations.getValue(e.path.substringBefore('/'))+"  ·  "+e.tool){selected=e}}
                        }
                        "changes"->{
                            Label("项目变更",latest.size.toString()+" 个文件    ·    2 段对话    ·    1 次手动保存")
                            data.feed.groupBy {it.thread}.forEach {(thread,events)->
                                GroupCard {
                                    WorkspacePanelHeader(thread,null){
                                        Text(if(events.first().turn==0)"编辑器" else "第 "+events.first().turn+" 轮",
                                            Modifier.padding(end=12.dp),fontSize=12.sp,color=colors.onSurfaceVariant)
                                    }
                                    for(e in events)Entry("diff",e.path.substringAfter('/'),
                                        locations.getValue(e.path.substringBefore('/'))+"  ·  "+e.tool,
                                        if(e.path==document)"M" else "A"){selected=e}
                                }
                            }
                        }
                        "blame"->{
                            val e=checkNotNull(event)
                            val dir=e.path.substringBefore('/')
                            Label(e.path.substringAfter('/'),if(dir=="Private")"应用私有目录" else "内部存储  /  "+dir)
                            GroupCard {
                                WorkspacePanelHeader("逐行归属","当前版本 · 按最后一次改写显示"){}
                                data.source.getValue(e.path).forEachIndexed {i,line->
                                    val who=data.owners.getValue(e.path)[i]
                                    val tint=when(who){
                                        "原有"->colors.onSurfaceVariant
                                        "字号"->Color(0xff485db5)
                                        "手动"->Color(0xff95621a)
                                        else->colors.primary
                                    }
                                    Row(Modifier.fillMaxWidth().padding(horizontal=15.dp,vertical=5.dp),
                                        verticalAlignment=Alignment.CenterVertically){
                                        Text((i+1).toString(),Modifier.width(23.dp),fontSize=12.sp,color=colors.onSurfaceVariant)
                                        Text(line,Modifier.weight(1f),fontSize=13.sp,fontFamily=FontFamily.Monospace)
                                        Text(who,Modifier.background(tint.copy(alpha=.09f),RoundedCornerShape(8.dp))
                                            .padding(horizontal=8.dp,vertical=3.dp),color=tint,fontSize=12.sp)
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                            }
                            if(e.thread!="手动调整" || data.feed.first().thread=="手动调整"){
                                GroupCard {
                                    WorkspacePanelHeader(e.thread,if(e.turn==0)"编辑器  ·  最近一次修改"
                                        else "第 "+e.turn+" 轮  ·  当时的修改"){}
                                    for(text in data.diffs.getValue(e.id)){
                                        val c=if(text.startsWith("−"))Color(0xffb14444) else Color(0xff157648)
                                        Text(text,Modifier.fillMaxWidth().background(c.copy(alpha=.08f))
                                            .padding(horizontal=16.dp,vertical=6.dp),color=c,fontFamily=FontFamily.Monospace,fontSize=13.sp)
                                    }
                                    if(e.thread=="手动调整")WorkbenchButton({
                                        working=true
                                        scope.launch {try {data=withContext(Dispatchers.IO){restore()}} finally {working=false}}
                                    },Modifier.fillMaxWidth(),!working){
                                        Glyph("undo",18)
                                        Spacer(Modifier.width(7.dp))
                                        Text("撤销这次编辑")
                                    }
                                }
                            }else Text("已恢复原来的页边距，其他修改已保留",Modifier.padding(8.dp),color=colors.primary)
                        }
                        else->{
                            Label(locations.getValue(page),page)
                            GroupCard {for(f in data.locations.getValue(page))Entry("file",f,project){
                                selected=latest.firstOrNull {it.path=="$page/$f"}
                            }}
                        }
                    }
                }
            }
        }
    }
}

class IncrementalWorkspacePreviewTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val run=InstrumentationRegistry.getInstrumentation()
    private val ctx=run.targetContext
    private fun capture(name:String){
        ui.waitForIdle()
        if(InstrumentationRegistry.getArguments().getString("probePreview")!="yes")return
        run.waitForIdleSync()
        android.os.SystemClock.sleep(320)
        val bitmap=run.uiAutomation.takeScreenshot()
        File(ctx.getExternalFilesDir(null),"incremental-$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        bitmap.recycle()
    }
    @Test fun modeBrowseBlameAndRestore(){
        ProbeSpace(ctx).use {space->space.open().use {journal->
            val a=ProbeJournal.Owner(project,"设置夜间配色",1,"配色")
            val b=ProbeJournal.Owner(project,"调大正文字号",2,"字号")
            val c=ProbeJournal.Owner(project,"手动调整",0,"手动")
            val original="[reader]\ntheme = auto\nfont = 16\nmargin = 12\nlineHeight = 1.6\n"
            val theme=original.replace("auto","night")
            val font=theme.replace("16","18")
            File(space.roots.getValue("Documents"),"reader.ini").writeText(original)
            journal.save(a,"Download/night.json",null,"{}")
            journal.save(a,document,original,theme)
            journal.save(b,document,theme,font)
            journal.save(b,"Private/reader.css",null,"body { font-size: 18px }")
            journal.save(c,document,font,font.replace("12","20"))
            val initial=journal.demo(space)
            val prefs=ctx.getSharedPreferences("incremental-preview",0)
            ActivityScenario.launch<Studio>(Intent(ctx,Studio::class.java).setAction(Intent.ACTION_SEND)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {host->
                host.onActivity {activity->activity.setContent {
                    AideTheme(prefs,false){
                        DemoScreen(initial){
                            journal.undo(journal.changes(project).last(),c.copy(thread="还原",call="撤销"))
                            journal.demo(space)
                        }
                    }
                }}
                ui.onNodeWithText("文件夹").performClick()
                ui.onNodeWithText("项目增量").performClick()
                ui.onNodeWithText("设备文件").assertIsDisplayed()
                capture("files")
                ui.onNodeWithText("文档").performClick()
                ui.onNodeWithText("reader.ini").assertIsDisplayed()
                ui.onNodeWithContentDescription("返回上一级").performClick()
                ui.onNodeWithText("Git").performClick()
                ui.onNodeWithText("项目变更").assertIsDisplayed()
                capture("changes")
                ui.onAllNodesWithText("reader.ini").onLast().performScrollTo().performClick()
                ui.onNodeWithText("+  theme = night").assertIsDisplayed()
                ui.onNodeWithText("+  margin = 20").assertDoesNotExist()
                ui.onNodeWithContentDescription("返回上一级").performClick()
                ui.onAllNodesWithText("reader.ini").onFirst().performClick()
                ui.onNodeWithText("+  margin = 20").assertIsDisplayed()
                ui.onNodeWithText("逐行归属").assertIsDisplayed()
                capture("blame")
                ui.onNodeWithText("撤销这次编辑").performScrollTo().performClick()
                ui.waitUntil(5000){ui.onAllNodesWithText("已恢复",substring=true).fetchSemanticsNodes().isNotEmpty()}
                assertEquals(font,journal.read(document))
                assertEquals(listOf("原有","配色","字号","原有","原有"),journal.blame(document))
            }
        }}
    }
}
