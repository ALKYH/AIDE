package com.alky.aide

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.core.content.FileProvider
import okhttp3.HttpUrl
import kotlinx.coroutines.delay
import java.io.File
import java.util.UUID

internal object NoteTargets {
    const val preference="phone.noteTarget"
    private val notes=Regex("(?i)note|memo|pad|笔记|便签|備忘|记事|記事|备忘|笔录")
    fun apps(ctx:Context,images:Boolean):List<SkyTarget>{
        val pm=ctx.packageManager
        fun receivers(action:String,type:String)=pm.queryIntentActivities(Intent(action).setType(type),0)
            .filter {it.activityInfo.exported}.map {it.activityInfo.packageName}.toSet()
        val editors=pm.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("text/plain"),0)
            .filter {it.activityInfo.exported && notes.containsMatchIn(it.activityInfo.name)}
            .map {it.activityInfo.packageName}.toSet()
        val text=receivers(Intent.ACTION_SEND,"text/plain")
        val accepted=if(images)text.intersect(receivers(Intent.ACTION_SEND_MULTIPLE,"image/jpeg")) else text
        return ctx.skyTargets().filter {app->app.pkg in accepted &&
            (app.pkg in editors || (listOf(app.label,app.pkg)+app.aliases).any(notes::containsMatchIn))}
    }
    fun resolve(options:List<SkyTarget>,task:String,preference:String):SkyTarget? {
        val named=options.filter {app->(listOf(app.label,app.pkg)+app.aliases).any {name->name.length>=3 && task.contains(name,true)}}
        if(named.isNotEmpty())return named.singleOrNull()
        if(preference.isNotBlank())return options.singleOrNull {it.pkg==preference}
        return options.singleOrNull()
    }
}

internal fun selectAttachments(note:ResearchNote,copied:Map<HttpUrl,ResearchImage>):Map<HttpUrl,ResearchImage> {
    val urls=note.sections.map {it.clip.page.hit.url}+copied.keys
    return urls.distinct().mapNotNull {url->copied[url]?.let {url to it}}.distinctBy {it.second.jpeg}.take(3).toMap()
}

internal class NoteTransfer(private val ui:PhoneSurface) {
    private val ctx=ui.context
    private val clipboard=ctx.getSystemService(ClipboardManager::class.java)
    fun destination(task:String):SkyTarget {
        val options=NoteTargets.apps(ctx,ResearchGoal.illustrated(task))
        if(options.isEmpty())throw ResearchIssue("未找到可接收资料的笔记应用，请安装支持分享图片的编辑器")
        val pref=ctx.getSharedPreferences("studio",0).getString(NoteTargets.preference,"").orEmpty()
        return NoteTargets.resolve(options,task,pref) ?: throw ResearchIssue("请在 phone-use 设置中选择笔记应用，或在目标中指定应用名")
    }
    private fun share(images:List<ResearchImage>):Intent {
        if(images.isEmpty())return Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"")
        val dir=File(ctx.cacheDir,"phone-clips").apply {mkdirs()}
        dir.listFiles()?.filter {System.currentTimeMillis()-it.lastModified()>3600000}?.forEach {it.delete()}
        val uris=ArrayList<Uri>()
        images.forEach {image->
            val file=File(dir,UUID.randomUUID().toString()+".jpg")
            file.writeBytes(Base64.decode(image.jpeg,Base64.NO_WRAP))
            uris+=FileProvider.getUriForFile(ctx,ctx.packageName+".releases",file)
        }
        val mime="image/jpeg"
        val clips=ClipData("phone-use",arrayOf(mime),ClipData.Item(uris.first()))
        uris.drop(1).forEach {clips.addItem(ClipData.Item(it))}
        return Intent(Intent.ACTION_SEND_MULTIPLE).setType(mime)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris).apply {clipData=clips}
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    private fun editor(app:SkyTarget)=ui.root(app)?.nodes()?.filter {it.isEditable && it.isEnabled && it.isVisibleToUser}
        ?.sortedBy {it.box().top}.orEmpty()
    private fun empty(n:Node)=n.isShowingHintText || n.text.isNullOrBlank() || n.text==n.hintText
    private fun photoCount(nodes:List<Node>)=maxOf(nodes.filter {it.isVisibleToUser && !it.isEditable &&
        it.box().width()<ui.screen.x/2}.maxOfOrNull {imagePagerCount(it.label)} ?: 0,
        nodes.filter {it.isVisibleToUser &&
        it.label.matches(Regex("""(?i)[^/\\\n]{1,140}\.(?:jpe?g|webp|png)"""))}.map {it.label}.distinct().size,
        nodes.count {n->
        n.className.toString().contains("Image") && n.isVisibleToUser &&
            n.box().width()>ui.screen.x/5 && n.box().height()>ui.screen.y/25
    })
    private suspend fun paste(app:SkyTarget,n:Node,text:String) {
        ui.check(app,n)
        if(!n.refresh() || !empty(n))throw ResearchIssue("输入框已有内容，已保留原文")
        n.performAction(Node.ACTION_FOCUS)
        delay(140)
        ui.check(app,n)
        if(!n.refresh() || !empty(n))throw ResearchIssue("输入位置已改变")
        clipboard.setPrimaryClip(ClipData.newPlainText("phone-use",text))
        delay(90)
        val paste=n.performAction(Node.ACTION_PASTE)
        ui.trace("paste-$paste")
        val ok=ui.waitFor(1800){if(n.refresh() && n.text?.toString()?.trim()==text.trim())true else null}
        if(ok!=true)throw ResearchIssue("未能核实粘贴结果，已保留草稿")
    }
    suspend fun save(app:SkyTarget,note:ResearchNote,album:Map<HttpUrl,ResearchImage>){
        val photos=album.values.toList()
        val body=buildString {
            appendLine(note.intro)
            note.sections.forEachIndexed {i,s->
                appendLine()
                appendLine("${i+1} · ${s.heading}")
                appendLine(s.text)
            }
            appendLine()
            appendLine(note.conclusion)
            appendLine()
            appendLine("资料与配图来源")
            (note.sections.map {it.clip.page.hit.url}+album.keys).distinct().forEach {appendLine(it)}
        }.trim()
        ui.status("新建笔记 · ${app.label}")
        ui.launch(app,share(photos))
        delay(480)
        val fields=ui.waitFor(5000){editor(app).takeIf {it.isNotEmpty()}}
            ?: throw ResearchIssue("未找到空白笔记编辑器，请检查应用首次启动设置")
        ui.trace("editor-${fields.size}-pictures-${photoCount(ui.root(app)?.nodes().orEmpty())}")
        if(fields.size !in 1..2 || !fields.all(::empty))throw ResearchIssue("编辑页不是新笔记，已停止写入")
        ui.status("正在粘贴笔记")
        val expected=if(fields.size==2)body else note.title+"\n\n"+body
        if(fields.size==2)paste(app,fields.first(),note.title)
        val field=editor(app).lastOrNull() ?: throw ResearchIssue("找不到正文输入框")
        paste(app,field,expected)
        delay(420)
        // Dismiss the IME, then use the editor's own save / navigate-up affordance.
        if(ui.service.windows.any {it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD})ui.back(app)
        ui.status("保存并重新打开")
        val nodes=ui.root(app)?.nodes().orEmpty()
        val save=nodes.firstOrNull {it.isVisibleToUser && it.isClickable && it.label.lowercase() in
            setOf("save","保存","done","完成","save note","保存笔记","navigate up","向上导航","go back","返回","back")}
        if(save!=null)ui.press(app,save) else if(editor(app).isNotEmpty())ui.back(app)
        delay(610)
        ui.launch(app)
        delay(420)
        fun card()=ui.root(app)?.nodes()?.firstOrNull {
            !it.isEditable && it.isVisibleToUser && it.label.startsWith(note.title)
        }
        var found=ui.waitFor(1000){card()}
        // A share can be stacked over a previously opened note. Navigate back
        // only inside the same editor, never select a dialog or alter the old note.
        if(found==null){
            val current=ui.root(app)?.nodes().orEmpty()
            if(current.any {it.isEditable} || current.any {it.isClickable &&
                    it.label.lowercase() in setOf("navigate up","向上导航","go back","返回","back")}){
                ui.back(app)
            }
            found=ui.waitFor(2800){card()}
        }
        if(found==null)throw ResearchIssue("已粘贴，未在笔记列表找到标题，请检查草稿")
        ui.trace("found-note")
        // Loading the thumbnail can replace the list row. Reacquire by title and
        // retry only a rejected click, never the share or paste.
        var opened=false
        for(attempt in 0..3){
            delay(if(attempt==0)180 else 260)
            val row=card() ?: continue
            if(ui.press(app,row)){opened=true;break}
        }
        if(!opened)throw ResearchIssue("已在列表看到标题，未能重新打开")
        delay(420)
        val verified=ui.waitFor(3500){
            val content=ui.root(app)?.nodes() ?: return@waitFor null
            val text=content.joinToString("") {it.label}.filterNot {it.isWhitespace()}
            if(verifyNoteText(note,text) && album.keys.all {it.toString() in text} &&
                photoCount(content)>=photos.size)true else null
        }
        if(verified!=true)throw ResearchIssue("已重新打开笔记，未能核实完整正文或配图")
    }
}

internal fun verifyNoteText(note:ResearchNote,text:String):Boolean {
    val normalized=text.filterNot {it.isWhitespace()}
    val parts=listOf(note.title,note.intro,note.conclusion)+
        note.sections.flatMap {listOf(it.heading,it.text,it.clip.page.hit.url.toString())}
    return parts.all {value->value.filterNot {it.isWhitespace()} in normalized}
}

internal fun imagePagerCount(label:String):Int {
    val match=Regex("""^(?:图片|Image )?(\d{1,2})\s*/\s*(\d{1,2})$""",RegexOption.IGNORE_CASE).matchEntire(label) ?: return 0
    val total=match.groupValues[2].toInt()
    return if(match.groupValues[1].toInt() in 1..total && total<=20)total else 0
}
