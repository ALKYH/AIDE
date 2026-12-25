package com.alky.aide

import android.content.Intent
import android.graphics.Bitmap
import android.os.*
import android.view.*
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Opt in with -e frameProbe yes on a disposable emulator running a release-like build.
 * No Compose test clock. All test switches stay outside production drawing code. */
@RequiresApi(31)
class UiFrameBenchmark {
    private val runner=InstrumentationRegistry.getInstrumentation()
    private val args=InstrumentationRegistry.getArguments()
    private val context=runner.targetContext
    private val passes=args.getString("passes")?.toIntOrNull()?.coerceIn(1,8) ?: 2
    private val thread=HandlerThread("Frame samples")
    private lateinit var host:Studio
    private var width=0f
    private var height=0f
    private var bottom=0f
    private val fields=intArrayOf(FrameMetrics.INTENDED_VSYNC_TIMESTAMP,FrameMetrics.TOTAL_DURATION,
        FrameMetrics.DEADLINE,FrameMetrics.UNKNOWN_DELAY_DURATION,FrameMetrics.INPUT_HANDLING_DURATION,
        FrameMetrics.ANIMATION_DURATION,FrameMetrics.LAYOUT_MEASURE_DURATION,FrameMetrics.DRAW_DURATION,
        FrameMetrics.SYNC_DURATION,FrameMetrics.COMMAND_ISSUE_DURATION,FrameMetrics.SWAP_BUFFERS_DURATION,
        FrameMetrics.GPU_DURATION)
    private val frames=ArrayList<LongArray>(1000)
    private val taps=ArrayList<Pair<Long,Float>>()
    private val listener=Window.OnFrameMetricsAvailableListener {_,metrics,dropped->
        val row=LongArray(fields.size+1)
        fields.forEachIndexed {i,field->row[i]=metrics.getMetric(field)}
        row[fields.size]=dropped.toLong()
        synchronized(frames){frames.add(row)}
    }
    private fun main(block:()->Unit)=runner.runOnMainSync(block)
    private fun sleep(ms:Long)=SystemClock.sleep(ms)
    private fun measure(name:String,block:()->Unit){
        synchronized(frames){frames.clear()}
        taps.clear()
        val start=System.nanoTime()
        block()
        val stop=System.nanoTime()
        sleep(110)
        val rows=synchronized(frames){frames.filter {it[0] in start..stop && it[1]>0}}
        check(rows.size>=4){"$name measured ${rows.size} frames"}
        // No logging in the measured interval. Export microseconds, then callback losses.
        val markers=taps.joinToString(""){(ns,x)->"CUE,$name,${ns/1000},$x\n"}
        runner.sendStatus(0,Bundle().apply {
            putString("stream",rows.joinToString("\n",prefix="\n"+markers,postfix="\n"){row->
                "FRAME,$name,"+row.indices.joinToString(","){i->
                    (if(i<fields.size)row[i]/1000 else row[i]).toString()
                }
            })
        })
    }
    private fun capture(name:String){
        if(args.getString("capture")!="yes")return
        val bmp=runner.uiAutomation.takeScreenshot()
        java.io.File(context.getExternalFilesDir(null),"probe-$name.png").outputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG,100,it)
        }
        bmp.recycle()
    }
    // Replay a time-based path through the activity, skipping stale moves when late.
    private fun gesture(x:Float,y:Float,toX:Float,toY:Float,duration:Int,hold:Int=95,captureDrag:Boolean=false){
        val down=SystemClock.uptimeMillis()
        fun send(action:Int,t:Float)=main {
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,
                width*(x+(toX-x)*t),height*(y+(toY-y)*t),0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            try{host.dispatchTouchEvent(event)}finally{event.recycle()}
        }
        send(MotionEvent.ACTION_DOWN,0f)
        if(duration>0){
            do {
                sleep(8)
                val t=((SystemClock.uptimeMillis()-down).toFloat()/duration).coerceAtMost(1f)
                send(MotionEvent.ACTION_MOVE,t)
            }while(t<1f)
        }
        if(captureDrag)capture("dragging")
        sleep(hold.toLong())
        if(duration==0)taps.add(System.nanoTime() to x)
        send(MotionEvent.ACTION_UP,1f)
    }
    private fun drag(older:Boolean,duration:Int=145){
        val a=if(older).14f else .68f
        val b=if(older).68f else .14f
        gesture(.57f,a,.57f,b,duration)
    }
    private fun tab(x:Float){gesture(x,bottom,x,bottom,0,42);sleep(520)}
    private fun setup(activity:Studio){
        host=activity
        val view=host.window.decorView
        width=view.width.toFloat()
        height=view.height.toFloat()
        val inset=view.rootWindowInsets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
        bottom=1f-(inset+38*view.resources.displayMetrics.density)/height
        check(width>0 && height>0 && view.isHardwareAccelerated)
        host.window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
    }
    private val turns=args.getString("turns")?.toIntOrNull()?.coerceIn(1,3000) ?: 48
    private fun history()=(1..turns).joinToString("\n\n"){n->
        listOf("你 · 检查第 $n 个模块的构建配置","工具 · 读取文件 · src/main/Module$n.kt",
            "助手 · **模块 $n** 的依赖版本一致。建议先运行 assembleDebug，再核对以下构建结果。\n\n"+
                "| 任务 | 结果 |\n| --- | --- |\n| 编译 | 成功 |\n| 测试 | 通过 |\n\n"+
                "~~~kotlin\nval build = \"debug-$n\"\n~~~").joinToString("\n\n"){encodeChatLine(it)}
    }
    private fun activity()=ActivityScenario.launch<Studio>(Intent(context,Studio::class.java)
        .setAction(Intent.ACTION_SEND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    @Test fun profile(){
        assumeTrue(Build.VERSION.SDK_INT>=31 && args.getString("frameProbe")=="yes" && Build.HARDWARE=="ranchu")
        val scenes=args.getString("scenes","app,effects,tools").split(',')
        thread.start()
        try {
            if("app" in scenes)app("append" in scenes)
            if("index" in scenes)index()
            if("effects" in scenes)effects()
            if("tokens" in scenes)tokens()
            if("rail" in scenes)rail()
            if("tools" in scenes)tools()
        }finally{thread.quitSafely()}
    }
    // The same encoded history and immutable append sequence on both builds.
    // This is a CPU probe, outside the measured window in app().
    private fun index(){
        val original=history()
        val samples=LongArray(24)
        val cache=ConversationRows()
        val cold=System.nanoTime()
        val initial=cache.read(original,false)
        val parse=System.nanoTime()-cold
        check(initial.size==turns*3)
        var next=original
        repeat(samples.size){i->
            next+="\n\n"+encodeChatLine("助手 · 追加记录 $i")
            val start=System.nanoTime()
            val rows=cache.read(next,false)
            samples[i]=System.nanoTime()-start
            check(rows.size==initial.size+i+1 && rows.first().body=="追加记录 $i")
        }
        check(initial.size==turns*3)
        runner.sendStatus(0,Bundle().apply {
            putString("stream","\nINDEX,$turns,${parse/1000},${samples.joinToString(","){(it/1000).toString()}}\n")
        })
    }
    private fun app(append:Boolean){
        val guide=context.getSharedPreferences("first-run",0)
        val settings=context.getSharedPreferences("studio",0)
        val complete=guide.getBoolean("complete",false)
        val messages=history()
        check(settings.getString("chat","").isNullOrEmpty())
        check(context.getSharedPreferences("projects",0).getString("active","default")=="default")
        guide.edit().putBoolean("complete",true).commit()
        settings.edit().putString("chat",messages).commit()
        try{
            activity().use {scene->
                sleep(2500)
                scene.onActivity {setup(it)}
                capture("chat")
                drag(true);drag(true);sleep(350)
                tab(.875f);capture("settings");tab(.625f)
                tab(.125f);capture("workspace");tab(.625f)
                tab(.375f);capture("output");tab(.625f)
                repeat(passes){pass->
                    measure("chat-$pass"){
                        repeat(4){drag(true)}
                        repeat(4){drag(false)}
                        sleep(280)
                    }
                    measure("read-$pass"){drag(true,900);drag(false,900);sleep(220)}
                    measure("tabs-$pass"){
                        tab(.875f);tab(.625f);tab(.125f);tab(.625f);tab(.375f);tab(.625f)
                    }
                    measure("dock-$pass"){
                        repeat(2){gesture(.625f,bottom,.13f,bottom,310);sleep(360)
                            gesture(.125f,bottom,.625f,bottom,310);sleep(360)}
                    }
                }
                if(append){
                    var next=messages
                    measure("append-0"){
                        repeat(18){i->
                            next+="\n\n"+encodeChatLine(if(i%2==0)"你 · 继续检查 $i" else "助手 · **已检查** $i")
                            settings.edit().putString("chat",next).apply()
                            sleep(180)
                        }
                        sleep(420)
                    }
                }
                capture("return")
                if(args.getString("capture")=="yes"){
                    gesture(.625f,bottom,.35f,bottom,280,captureDrag=true)
                    sleep(520)
                    capture("dropped")
                }
                scene.onActivity {it.window.removeOnFrameMetricsAvailableListener(listener)}
            }
        } finally{
            settings.edit().remove("chat").commit()
            guide.edit().putBoolean("complete",complete).commit()
        }
    }

    private fun fixture(run:()->Unit,dark:Boolean=false,content:@Composable ()->Unit){
        val key="frame-probe-"+UUID.randomUUID()
        try{
            val prefs=context.getSharedPreferences(key,0)
            activity().use {scene->
                scene.onActivity {it.setContent {AideTheme(prefs,dark,content)}}
                sleep(900)
                scene.onActivity {setup(it)}
                run()
                main {
                    host.window.removeOnFrameMetricsAvailableListener(listener)
                    host.setContent {}
                }
            }
        }finally{context.deleteSharedPreferences(key)}
    }

    // Replay the same transcript and drag paths, alternating order to limit
    // warmup bias. "live" includes text sampling and concurrent tool receipts.
    private fun tokens(){
        var mode by mutableStateOf("off")
        val modes=listOf("off","grid","live")
        val transcript=history()
        fixture({
            drag(true);drag(false)
            repeat(passes){pass->
                for(case in if(pass%2==0)modes else modes.reversed()){
                    main {mode=case}
                    sleep(450)
                    drag(true);drag(false);sleep(180)
                    measure("tokens-$case-$pass"){
                        repeat(2){drag(true,340)}
                        repeat(2){drag(false,340)}
                    }
                }
            }
        }){
            val display=LocalDisplay.current.copy(tokenFlow=mode!="off")
            val flow=remember(mode){TokenFlow()}
            CompositionLocalProvider(LocalDisplay provides display,LocalTokenFlow provides flow.takeIf {mode!="off"}){
                LaunchedEffect(flow){
                    if(mode=="grid")return@LaunchedEffect
                    val pulse=TokenPulse(flow)
                    val receipt="工具回执".repeat(128)
                    var index=0
                    while(true){
                        if(index++%20==0)pulse.up(receipt)
                        pulse.down("模型增量")
                        kotlinx.coroutines.delay(40)
                    }
                }
                GlassNavigationLayout(0,{},pageBackground=Modifier.background(MaterialTheme.colorScheme.surface),
                    dockOverBackground=true){
                    TokenBackdrop(flow)
                    Column(Modifier.fillMaxSize().padding(horizontal=chatGutter()).padding(bottom=dockInset())){
                        ChatPage(transcript,"",{},{},false,false,"本地",listOf("本地"),{},{},true,null,
                            mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                    }
                }
            }
        }
    }

    private fun rail(){
        val sample=history()
        val complex=sample.replace("建议先运行","**先核对** `app/src/Main.kt` 的输出。建议先运行")
        fixture({
            sleep(850)
            drag(true,340)
            sleep(600)
            capture("dark-md")
            repeat(passes){i->
                measure("rail-$i"){
                    repeat(2){
                        gesture(.952f,.64f,.952f,.16f,665,60)
                        gesture(.952f,.16f,.952f,.64f,665,60)
                    }
                    sleep(270)
                }
                measure("md-$i"){
                    repeat(3){drag(true,340)}
                    repeat(3){drag(false,340)}
                    sleep(250)
                }
            }
        },dark=true){
            GlassNavigationLayout(0,{},pageBackground=Modifier.background(MaterialTheme.colorScheme.surface),
                dockOverBackground=true){
                Column(Modifier.fillMaxSize().padding(horizontal=chatGutter()).padding(bottom=dockInset())){
                    ChatPage(complex,"",{},{},false,false,"本地",listOf("本地"),{},{},true,null,
                        mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop=null)
                }
            }
        }
    }

    private fun effects(){
        var mode by mutableStateOf("full")
        val modes=listOf("full","noMotion","noEdges","noGlass","plain")
        fixture({
            drag(true);drag(false)
            repeat(passes){pass->
                for(case in if(pass%2==0)modes else modes.reversed()){
                    main {mode=case}
                    sleep(260)
                    drag(true);drag(false);sleep(150)
                    measure("$case-$pass"){
                        repeat(3){drag(true)}
                        repeat(3){drag(false)}
                        sleep(200)
                    }
                }
            }
        }){
            val glass=mode!="noGlass" && mode!="plain"
            val motion=mode!="noMotion" && mode!="plain"
            val edges=mode!="noEdges" && mode!="plain"
            GlassNavigationLayout(0,{},hideDock=!glass){
                Column(Modifier.fillMaxSize().padding(horizontal=chatGutter()).padding(bottom=dockInset())){
                    ChatStack(glass,history={area,inset,layer->
                        val state=rememberLazyListState(150)
                        val record=when {
                            motion->area.chatBackdrop(if(edges)null else layer,state)
                            layer==null || edges->area
                            else->area.drawWithContent {
                                layer.renderEffect=null
                                layer.record {this@drawWithContent.drawContent()}
                                drawLayer(layer)
                            }
                        }
                        LazyColumn(if(edges)record.conversationEdges(state,false,layer) else record,
                            state=state,contentPadding=PaddingValues(bottom=inset)){
                            items(400){i->
                                Box(Modifier.fillMaxWidth().height(66.dp).padding(vertical=3.dp)
                                    .background(MaterialTheme.colorScheme.surfaceContainer,ComposerShape).padding(14.dp)){
                                    Text("模块 $i · 检查依赖和构建结果",style=chatBody())
                                }
                            }
                        }
                    }){layer,origin->
                        ComposerSurface(ChatSignal.Idle,layer,origin){
                            Box(Modifier.fillMaxWidth().height(104.dp).padding(16.dp)){Text("发送消息",style=chatBody())}
                        }
                    }
                }
            }
        }
    }

    private fun tools(){
        val key="frame-tools-"+UUID.randomUUID()
        val model=ChatTimeline(context.getSharedPreferences(key,0))
        val controls=TimelineActions(model,true,{},null,"",{},{emptyList()},{_,_->},null,{})
        var messages by mutableStateOf("你 · 检查一下构建结果")
        fun batch(turn:Int){
            var calls=emptyList<String>()
            main {
                calls=listOf("list_files","read_file","git_status").map {
                    model.startCall(it,JSONObject().put("path","src/main/Module.kt"),"t$turn","b$turn")
                }
                messages+=calls.joinToString(""){"\n\n工具 · @$it"}
            }
            if(turn<0 && args.getString("capture")=="yes"){
                sleep(248)
                capture("arrival")
            }
            sleep(710)
            main {calls.forEach {model.finishCall(it,"ok","已完成检查，没有发现错误")}}
            sleep(830)
        }
        try{
            fixture({
                batch(-1)
                repeat(passes){pass->
                    measure("tools-$pass"){batch(pass*2);batch(pass*2+1)}
                }
                capture("tools")
            }){
                CompositionLocalProvider(LocalTimeline provides controls){
                    GlassNavigationLayout(0,{}){
                        Column(Modifier.fillMaxSize().padding(horizontal=chatGutter()).padding(bottom=LocalDockInset.current)){
                            ChatPage(messages,"",{},{},true,false,"本地",listOf("本地"),{},{},true,null,
                                mode=AgentMode.EXECUTE,chooseMode={},goal="",continueGoal={},finishGoal={},stop={})
                        }
                    }
                }
            }
        }finally{context.deleteSharedPreferences(key)}
    }
}
