package com.alky.aide

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo as Node
import kotlinx.coroutines.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.UUID

internal fun Node.box()=Rect().also {getBoundsInScreen(it)}
internal val Node.role get()=extras.getString("AccessibilityNodeInfo.chromeRole").orEmpty()
internal val Node.label get()=(text ?: contentDescription ?: hintText ?: "").toString().trim()
internal val Node.link get()=extras.getString("AccessibilityNodeInfo.targetUrl").orEmpty()
internal fun Node.nodes(limit:Int=300):List<Node> {
    val result=ArrayList<Node>()
    fun visit(node:Node,depth:Int){
        if(depth>45 || result.size>=limit)return
        if(node.isPassword || (Build.VERSION.SDK_INT>=34 && node.isVisibleToUser && node.isAccessibilityDataSensitive))
            throw ResearchIssue("敏感页面已停止操作")
        result+=node
        for(i in 0 until node.childCount){
            if(result.size>=limit)break
            node.getChild(i)?.let {visit(it,depth+1)}
        }
    }
    visit(this,0)
    return result
}

internal class PhoneSurface(val context:Context,val overlay:SkyOverlay,val screen:Point,val guard:()->Unit){
    private val started=SystemClock.elapsedRealtime()
    val service get()=SkyAccessibility.connected ?: throw ResearchIssue("请在系统设置开启 AIDE 无障碍")
    fun trace(label:String){
        if(context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0)
            Log.d("DeviceResearch","$label ms=${SystemClock.elapsedRealtime()-started}")
    }
    suspend fun status(label:String){
        guard()
        overlay.state(label)
    }
    fun root(app:SkyTarget):Node? {
        guard()
        return service.rootInActiveWindow?.takeIf {it.packageName?.toString()==app.pkg}
    }
    fun check(app:SkyTarget,node:Node?=null){
        val current=root(app)
        if(current==null || (node!=null && (node.windowId!=current.windowId || node.packageName?.toString()!=app.pkg)) ||
            context.skyTarget(app.pkg)?.uid!=app.uid)throw ResearchIssue("前台应用已变化，已取消未执行的动作")
    }
    suspend fun <T:Any> waitFor(ms:Long,read:()->T?):T? {
        val start=SystemClock.elapsedRealtime()
        do {
            currentCoroutineContext().ensureActive()
            read()?.let {return it}
            delay(105)
        }while(SystemClock.elapsedRealtime()-start<ms)
        return null
    }
    suspend fun launch(app:SkyTarget,intent:Intent?=null){
        guard()
        check(context.skyTarget(app.pkg)?.uid==app.uid){"应用身份已改变"}
        overlay.app(app.label)
        withContext(Dispatchers.Main.immediate){
            guard()
            if(intent==null)context.launchSkyApp(app)
            else context.startActivity(intent.setPackage(app.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        waitFor(6500){root(app)} ?: throw ResearchIssue("未能切换到 ${app.label}")
    }
    suspend fun back(app:SkyTarget){
        check(app)
        if(!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))throw ResearchIssue("无法返回")
        delay(280)
    }
    suspend fun press(app:SkyTarget,node:Node,long:Boolean=false):Boolean {
        check(app,node)
        if(!node.refresh() || !node.isVisibleToUser || !node.isEnabled)return false
        if(!long && node.performAction(Node.ACTION_CLICK))return true
        val box=node.box()
        if(box.isEmpty || !Rect(0,0,screen.x,screen.y).contains(box))return false
        val path=Path().apply {moveTo(box.exactCenterX(),box.exactCenterY())}
        val gesture=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,if(long)570 else 60)).build()
        check(app,node)
        if(!service.dispatchGesture(gesture,null,null))return false
        delay(if(long)605 else 110)
        return true
    }
}

private val challenge=Regex("(?i)performing security verification|verif(?:y|ying) (?:that )?you are (?:a )?human|verifies you are not a bot|checking your browser|请完成安全验证|正在验证您是否是真人")
internal fun verificationPage(title:String,paragraphs:List<String>)=
    challenge.containsMatchIn(title+" "+paragraphs.take(3).joinToString(" "))

internal class DeviceResearch(context:Context,overlay:SkyOverlay,screen:Point,
    private val config:SkyLaunch,guard:()->Unit) {
    private val ui=PhoneSurface(context,overlay,screen,guard)
    private lateinit var browser:SkyTarget
    private var results=emptyList<Pair<ResearchHit,Node>>()
    private var onResults=false
    private var engineHost=""
    private var engine=0
    private var previousPage=emptyList<String>()
    private var startedBrowser=false
    private val copied=linkedMapOf<HttpUrl,ResearchImage>()
    private val checked=mutableMapOf<HttpUrl,Int>()
    private val preflight=ResearchHttp()
    // Only rank the selected public results by availability. No text or pictures
    // from preflight are admitted as evidence. Those must come from the browser.
    suspend fun prioritized(hits:List<ResearchHit>,wantImage:Boolean):List<ResearchHit> = coroutineScope {
        val probes=hits.take(5).associateWith {hit->async {
            withTimeoutOrNull(1800){
                try {
                    val (url,doc)=preflight.document(hit.url)
                    val page=ResearchWeb.article(doc,hit.copy(url=url))
                    when {
                        page==null->0
                        wantImage && page.pictures.isEmpty()->1
                        else->2
                    }
                }catch(e:CancellationException){throw e}catch(_:Exception){0}
            } ?: 0
        }}
        // Bound the delay for the first navigation. Slow probes are cancelled.
        withTimeoutOrNull(880){probes.values.awaitAll()}
        for((hit,job) in probes){
            if(job.isCompleted)checked[hit.url]=job.await() else job.cancel()
        }
        hits.sortedByDescending {checked[it.url] ?: 0}
    }
    private val nonce=UUID.randomUUID().toString()

    suspend fun execute(task:String,parent:PhoneParent?=null,usage:((ContextUsage)->Unit)?=null):String {
        ui.guard()
        val ctx=ui.context
        val apps=ctx.skyTargets()
        val view=Intent(Intent.ACTION_VIEW,Uri.parse("https://example.org/")).addCategory(Intent.CATEGORY_BROWSABLE)
        val browsers=ctx.packageManager.queryIntentActivities(view,PackageManager.MATCH_DEFAULT_ONLY).map {it.activityInfo.packageName}
        val default=ctx.packageManager.resolveActivity(view,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        browser=apps.requestedApps(task).firstOrNull {it.pkg in browsers} ?: apps.firstOrNull {it.pkg==default && it.pkg in browsers}
            ?: apps.singleOrNull {it.pkg in browsers} ?: throw ResearchIssue("请先在手机上选择默认浏览器")
        val notes=NoteTransfer(ui)
        val target=notes.destination(task)
        ui.status("规划搜索 · ${browser.label} → ${target.label}")
        ui.trace("start")
        val research=PhoneResearch({config.researchEngine(ctx,nonce,parent,usage)},ui.guard,
            {frame->ui.trace("phase-"+frame.stage)},ui::trace,this)
        val note=research.run(task)
        ui.guard()
        val album=selectAttachments(note,copied)
        if(ResearchGoal.illustrated(task) && album.size<(ResearchGoal.requestedPictures(task) ?: 1))throw ResearchIssue("未能核实所需的配图")
        ui.check(browser)
        notes.save(target,note,album)
        ui.trace("verified")
        return "已在 ${target.label} 保存并重新打开《${note.title}》 · ${note.sites.size} 个正文来源网站 · ${album.size} 张配图\n\n"+note.summary()
    }

    private fun webRoot(node:Node,level:Int=0):Node? {
        if(node.role=="rootWebArea" || node.className=="android.webkit.WebView" && node.childCount>0)return node
        if(level<20)for(i in 0 until node.childCount)node.getChild(i)?.let {child->webRoot(child,level+1)?.let{return it}}
        return null
    }
    private fun address(root:Node):HttpUrl? {
        // Read the location only from native browser chrome. Page edit fields, history
        // and address suggestions must never become navigation or model input.
        fun find(n:Node,d:Int):HttpUrl? {
            if(d>20 || n.role=="rootWebArea" || n.className=="android.webkit.WebView")return null
            if(n.isVisibleToUser && !n.isPassword && n.isEditable && !n.isFocused){
                val text=n.text?.toString().orEmpty()
                if(text.isNotBlank() && !text.contains(" "))return ResearchWeb.url(if("://" in text)text else "https://$text")
            }
            for(i in 0 until n.childCount)n.getChild(i)?.let {find(it,d+1)?.let {value->return value}}
            return null
        }
        return find(root,0)
    }
    private fun anchors(web:Node):List<Pair<ResearchHit,Node>> {
        val items=web.nodes(415).filter {it.role=="link" && it.isClickable && it.link.isNotBlank() && it.label.length>=5}
        return items.mapNotNull {n->
            val url=ResearchWeb.searchTarget(n.link) ?: return@mapNotNull null
            if(ResearchWeb.domain(url)==engineHost || url.encodedPath.endsWith(".pdf",true))return@mapNotNull null
            val related=items.filter {it.link==n.link}.maxByOrNull {it.label.length}?.label.orEmpty()
            ResearchHit(url,n.label.take(140),related.take(240)) to n
        }.distinctBy {it.first.url}.take(12)
    }

    suspend fun search(queries:List<String>):List<ResearchHit> {
        ui.status("浏览器搜索 · "+queries.first().take(40))
        val providers=listOf("https://html.duckduckgo.com/html/","https://www.google.com/search","https://www.bing.com/search")
        for(i in providers.indices){
            val slot=(i+engine)%providers.size
            val base=providers[slot]
            val query=queries.getOrElse(i){queries.first()}
            require(ResearchGoal.validQuery(query))
            val url=base.toHttpUrl().newBuilder().addQueryParameter("q",query).build()
            engineHost=ResearchWeb.domain(url)
            if(startedBrowser)ui.check(browser)
            ui.launch(browser,Intent(Intent.ACTION_VIEW,Uri.parse(url.toString())).addCategory(Intent.CATEGORY_BROWSABLE)
                .putExtra(android.provider.Browser.EXTRA_APPLICATION_ID,ui.context.packageName))
            startedBrowser=true
            delay(290)
            val links=ui.waitFor(2650){
                val root=ui.root(browser) ?: return@waitFor null
                val current=address(root) ?: return@waitFor null
                if(ResearchWeb.domain(current)!=engineHost)return@waitFor null
                val web=webRoot(root) ?: return@waitFor null
                anchors(web).takeIf {it.size>=2}
            } ?: continue
            engine=slot
            results=links
            onResults=true
            ui.trace("results-${links.size}")
            return links.map {it.first}
        }
        return emptyList()
    }

    private fun paragraphs(nodes:List<Node>):List<String> {
        val values=mutableListOf<String>()
        val line=StringBuilder()
        fun flush(){
            val text=line.toString().trim().replace(Regex("\\s+")," ")
            if(text.length>=24 && !sensitiveLabel.containsMatchIn(text))values+=text.take(720)
            line.clear()
        }
        nodes.forEach {n->
            when(n.role){
                "paragraph","heading","listItem","row","figure","section","article","main","navigation"->{
                    flush()
                    if(n.childCount==0 && !n.isEditable && !n.isClickable && n.text!=null){
                        line.append(n.text)
                        flush()
                    }
                }
                "staticText"->{
                    if(line.length>650)flush()
                    line.append(n.label)
                }
                else->if(n.childCount==0 && !n.isClickable && !n.isEditable && n.role !in setOf("image","link","button") &&
                    (n.text?.length ?: 0)>=24){
                    flush()
                    line.append(n.text)
                    flush()
                }
            }
        }
        flush()
        return values.distinct().take(48)
    }
    suspend fun visit(hit:ResearchHit,illustrated:Boolean):ResearchClip? {
        ui.status("阅读 · ${hit.url.host}")
        if(ui.waitFor(1700){ui.root(browser)}==null)throw ResearchIssue("请返回浏览器后继续")
        ui.check(browser)
        val node=results.firstOrNull {it.first.url==hit.url}?.second ?: return null
        // Browser result links may point at an intermediate tracking page. Open
        // their validated final destination in the user's browser, reusing our tab.
        val clicked=onResults && node.refresh() && !node.box().isEmpty &&
            ResearchWeb.url(node.link)==hit.url && node.performAction(Node.ACTION_CLICK)
        var retry=false
        if(clicked){
            ui.trace("open-link")
            // Some virtual link nodes acknowledge a click without navigating.
            // Retry only if the original result is still foreground and unchanged.
            delay(640)
            val active=ui.root(browser)
            retry=active!=null && active.windowId==node.windowId &&
                address(active)?.let(ResearchWeb::domain)==engineHost &&
                node.refresh() && ResearchWeb.url(node.link)==hit.url
            if(retry)ui.trace("link-unchanged")
        }
        if(!clicked || retry){
            ui.check(browser)
            ui.launch(browser,Intent(Intent.ACTION_VIEW,Uri.parse(hit.url.toString())).addCategory(Intent.CATEGORY_BROWSABLE)
                .putExtra(android.provider.Browser.EXTRA_APPLICATION_ID,ui.context.packageName))
            ui.trace("open-result")
        }
        onResults=false
        if(!clicked || retry)delay(310)
        var status="no-window"
        var observed=emptyList<Node>()
        val article=ui.waitFor(if(checked[hit.url]==2)4100 else 2850){
            val root=ui.root(browser) ?: return@waitFor null
            status="no-address"
            val url=address(root) ?: return@waitFor null
            status="other-domain"
            if(ResearchWeb.domain(url)!=ResearchWeb.domain(hit.url))return@waitFor null
            status="no-web"
            val web=webRoot(root) ?: return@waitFor null
            val nodes=web.nodes(if(checked[hit.url]==2)650 else 465)
            val text=paragraphs(nodes)
            observed=nodes
            status="short-${nodes.size}-${text.size}"
            if(verificationPage(web.label,text)){
                status="verification"
                return@waitFor null
            }
            if(text==previousPage)return@waitFor null
            if(text.sumOf {it.length}<220)return@waitFor null
            Triple(url,web.label.ifBlank {hit.title},text)
        } ?: run {ui.trace("no-text-$status");return null}
        previousPage=article.third
        ui.trace("read-${article.third.size}")
        val page=ResearchPage(hit.copy(url=article.first,title=article.second.take(145)),article.third,emptyList())
        val image=if(illustrated)copyPicture(page.hit.url,observed) else null
        if(image!=null)copied[page.hit.url]=image
        return ResearchClip(page,image)
    }

    private suspend fun copyPicture(location:HttpUrl,observed:List<Node>):ResearchImage? {
        ui.status("选择正文图片")
        val bad=Regex("(?i)logo|avatar|icon|pixel|widget|sprite|banner|tracking|advert|\\.svg|placeholder")
        val rejected=mutableSetOf<String>()
        repeat(3){attempt->
            val root=ui.root(browser) ?: return null
            val web=webRoot(root) ?: return null
            val pictures=(if(attempt==0)observed else web.nodes(320)).filter {it.role=="image" && it.isVisibleToUser &&
                it.link !in rejected && !bad.containsMatchIn(it.link) && it.box().width()>ui.screen.x/3}
            val pic=pictures.firstOrNull {it.box().height()>ui.screen.y/10}
            if(pic==null){
                if(attempt==2)return null
                ui.check(browser,web)
                if(attempt==0 && pictures.isNotEmpty())pictures.first().performAction(Node.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                else if(!web.performAction(Node.ACTION_SCROLL_FORWARD))return null
                delay(410)
                return@repeat
            }
            val src=ResearchWeb.url(pic.link) ?: location
            if(pic.box().height()<ui.screen.y/5 && (pic.box().bottom>=web.box().bottom || pic.box().top<=web.box().top)){
                pic.performAction(Node.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                delay(220)
            }
            if(!ui.press(browser,pic,true))return@repeat
            val menu=ui.waitFor(1450){
                val dialog=ui.root(browser) ?: return@waitFor null
                if(dialog.windowId==pic.windowId && webRoot(dialog)!=null)return@waitFor null
                dialog.nodes(110).firstOrNull {it.label.lowercase() in setOf("copy image","复制图片","复制图像","複製圖片") && it.isVisibleToUser}
            }
            if(menu==null){
                ui.trace("no-image-menu")
                val active=ui.root(browser)
                if(active!=null && active.windowId!=pic.windowId && webRoot(active)==null)ui.back(browser)
                return null
            }
            val since=System.currentTimeMillis()
            if(!ui.press(browser,menu))return null
            ui.status("复制图片")
            delay(190)
            val uri=ui.overlay.copiedImage(browser,since) ?: run {ui.trace("no-clip");return null}
            ui.guard()
            val data=try {
                ui.context.contentResolver.openInputStream(uri)?.use {input->
                    val out=java.io.ByteArrayOutputStream()
                    val buf=ByteArray(32768)
                    while(true){
                        val n=input.read(buf)
                        if(n<0)break
                        if(out.size()+n>5000000)return null
                        out.write(buf,0,n)
                    }
                    out.toByteArray()
                }
            }catch(_:java.io.IOException){null} ?: return null
            ui.waitFor(1400){ui.root(browser)}
            ui.trace("copied-${data.size}")
            val image=researchImage(src,data)
            if(image!=null && copied.values.none {it.jpeg==image.jpeg})return image
            if(pic.link.isNotBlank())rejected+=pic.link else return null
        }
        return null
    }
}
