package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.TabRowWithContour

private enum class ChangeView(val label:String){Info("变更详情"),Blame("逐行归属"),Undo("撤销这次修改"),Confirm("确认中断记录")}
private data class ChangeRequest(val change:DeviceChange,val view:ChangeView)
internal enum class DeviceChangePage(val title:String){
    Files("按文件"),Threads("按对话"),Timeline("时间线"),Monitor("监控")
}
private val changeTabs=DeviceChangePage.entries.map {it.title}
private val assistantPage=DeviceChangePage.Monitor.ordinal
private const val pathPage=4
private data class ChangeFeed(val records:List<DeviceChange>,val net:List<DeviceChange>,val roots:Map<String,String>,
    val titles:Map<String,String>,val rounds:Map<String,Int>,val more:Boolean,val liveTurn:String?=null){
    val byFile=records.groupBy {it.path}
    val grouped=records.groupBy {it.author.thread}
    val directories=byFile.values.count {it.first().directory}
    val reversed=records.count {it.undone}
    val impactSummary=listOfNotNull(
        (byFile.size-directories).toString()+" 个文件",
        if(directories>0)"$directories 个目录" else null,
        records.size.toString()+" 次操作"
    ).joinToString(" · ")
}
private val emptyFeed=ChangeFeed(emptyList(),emptyList(),emptyMap(),emptyMap(),emptyMap(),false)

private fun SharedPreferences.describeThread(thread:String,rounds:MutableMap<String,Int>):String{
    if(thread.isEmpty())return "手动操作"
    val key=if(thread==getString("chatThread","first"))"chat" else "thread."+thread
    val chat=getString(key,null).orEmpty()
    // Count all user turns, including those that did not edit anything. The
    // same escaped role separator and offset keys are used by ChatTimeline.
    var offset=if(chat.startsWith("你 · "))0 else chat.indexOf("\n\n你 · ").let {if(it<0)-1 else it+2}
    var number=0
    var first:String?=null
    while(offset>=0){
        if(first==null)first=chat.substring(offset+4,minOf(offset+52,chat.length)).substringBefore('\n').trim()
        number++
        getString("turn.$thread.$offset",null)?.let {rounds[it]=number}
        val next=chat.indexOf("\n\n你 · ",offset+4)
        offset=if(next<0)-1 else next+2
    }
    return first?.takeIf {it.isNotEmpty()} ?: "对话 "+thread.take(6)
}

private fun DeviceJournal.historyPage(limit:Int,thread:String?=null,liveTurn:String?=null):ChangeFeed{
    // The assistant view is scoped before paging. A busy unrelated conversation
    // cannot hide an older turn, and live updates need no project-wide net fold.
    val rows=if(thread==null)recent(limit+1) else agentEvents(thread,liveTurn)
    val net=if(thread==null)net() else emptyList()
    val more=thread==null && rows.size>limit
    val records=if(more)rows.take(limit) else rows
    val rounds=mutableMapOf<String,Int>()
    // A long running task may write frequently. Avoid reparsing its complete,
    // still streaming transcript on every write just to assign a turn number.
    val live=liveTurn.takeIf {thread!=null}
    val names=if(live!=null && thread!=null)mapOf(thread to "当前对话")
        else records.map {it.author.thread}.distinct().associateWith {files.ws.preferences.describeThread(it,rounds)}
    return ChangeFeed(records,net,runCatching {files.list("").associate {it.path to it.name}}.getOrDefault(emptyMap()),names,rounds,more,live)
}

private fun DeviceChange.kindName()=when {
    inverse!=null->"撤销"
    kind=="A"->"新建"
    kind=="D"->"删除"
    kind=="R"->"移动"
    else->"修改"
}
private fun stateName(state:String)=when(state){
    "conflict"->"版本冲突"
    "unavailable"->"位置不可用"
    "recovered"->"中断待核对"
    "superseded"->"有更新版本"
    "pending"->"写入中"
    else->""
}
private fun DeviceChange.sourceLabel(feed:ChangeFeed):String{
    if(inverse!=null)return "撤销 #"+inverse
    val who=author
    val label=reviewTool(who.tool)?.title ?: who.tool
    if(who.thread.isEmpty() || who.turn.isEmpty())return label
    val round=feed.rounds[who.turn]
    val id=when{who.turn==feed.liveTurn->"本轮";round==null->"#"+who.turn.take(6);else->"第 "+round+" 轮"}
    return id+" · "+label
}

@Composable internal fun DeviceChanges(journal:DeviceJournal,compact:Boolean,revision:Int,busy:Boolean,open:(String)->Unit,
    showDiff:(DeviceChange)->Unit,changed:()->Unit,modifier:Modifier,active:Boolean,editor:()->Unit,
    changePage:MutableState<DeviceChangePage>?=null,liveTurn:String?=null,monitor:MonitorActions?=null){
    val thread by pref(journal.files.ws.preferences,"chatThread","first")
    val visiblePage:MutableState<DeviceChangePage> = changePage ?: rememberSaveable {mutableStateOf(DeviceChangePage.Files)}
    var selectedTab by visiblePage
    val page=selectedTab.ordinal
    var focus by rememberSaveable(page){mutableStateOf("")}
    val mode=if(focus.isNotBlank())pathPage else page
    val assistant=mode==assistantPage
    var limit by remember {mutableIntStateOf(if(compact)80 else 240)}
    var refresh by remember {mutableIntStateOf(0)}
    var selected by remember {mutableStateOf<ChangeRequest?>(null)}
    var options by remember {mutableStateOf(false)}
    var clear by remember {mutableStateOf<Long?>(null)}
    var checking by remember {mutableStateOf(false)}
    var checks by remember {mutableStateOf(emptyMap<Long,String>())}
    val scope=rememberCoroutineScope()
    var feed by remember(journal){mutableStateOf<ChangeFeed?>(null)}
    var assistantFeed by remember(journal,thread,liveTurn){mutableStateOf<ChangeFeed?>(null)}
    var failure by remember {mutableStateOf("")}
    var note by remember(assistant) {mutableStateOf("")}
    val touch=LocalTouch.current
    LaunchedEffect(journal,revision,refresh,limit,assistant,thread.takeIf {assistant},liveTurn.takeIf {assistant}){
        failure=""
        checks=emptyMap()
        try {
            val fresh=withContext(Dispatchers.IO){journal.historyPage(limit,thread.takeIf {assistant},liveTurn)}
            if(assistant)assistantFeed=fresh else feed=fresh
        }
        catch(e:CancellationException){throw e}
        catch(e:Exception){failure=e.localizedMessage ?: "未能加载项目变更"}
    }
    val current=if(assistant)assistantFeed else feed
    val data=current ?: emptyFeed
    val back=rememberBackPreview(!compact && active && selected==null && clear==null){if(focus.isNotBlank())focus="" else editor()}
    Column(modifier.fillMaxSize().backPreview(back)){
        if(failure.isNotBlank())DeviceRetry("重新加载",failure){refresh++}
        val history=feed ?: emptyFeed
        val events=history.records
        val byFile=history.byFile
        val grouped=history.grouped
        val pending=remember(history){
            // A recovery can be confirmed between the two metadata reads.
            val verified=history.net.mapTo(mutableSetOf()){it.id}
            events.filter {it.state!="applied" && it.id !in verified}
        }
        val summary=when{
            current==null->if(failure.isBlank())"正在读取历史…" else "未能读取记录"
            assistant->(if(liveTurn!=null)"本轮写入 " else "最近写入 ")+data.impactSummary
            else->listOfNotNull(
                "净变更 "+history.net.size+" 项",
                grouped.keys.count {it.isNotBlank()}.takeIf {it>0}?.let {"$it 段对话"},
                grouped[""]?.size?.let {"手动 $it 次"}
            ).joinToString(" · ")
        }
        fun verify(){
            if(checking)return
            checking=true
            scope.launch {
                try{
                    val results=withContext(Dispatchers.IO){
                        journal.recover()
                        data.net.associate {record->
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            record.id to journal.status(record)
                        }
                    }
                    if(feed===data){
                        checks=results
                        val issues=results.values.count {it=="conflict" || it=="unavailable"}
                        note=if(issues>0)issues.toString()+" 项需要检查，请查看变更详情" else "已核对 "+results.size+" 项净变更"
                        if(pending.isNotEmpty())refresh++
                    }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){failure=e.localizedMessage ?: "核对失败"}
                finally{checking=false}
            }
        }
        val heading:@Composable ()->Unit={
            WorkspacePanelHeader(when{assistant->"变更监控";focus.isEmpty()->"项目变更";else->focus.substringAfterLast('/')},
                if(focus.isEmpty())summary else focus.deviceParent().deviceLabel(data.roots)){
                if(focus.isNotBlank())ActionIcon("back","返回全部变更"){focus=""}
                ActionIcon("refresh","刷新项目变更",!checking){refresh++;note=""}
                if(compact && focus.isEmpty())ActionIcon(if(assistant)"diff" else "skill",if(assistant)"返回全部变更" else "查看变更监控"){
                    selectedTab=if(assistant)DeviceChangePage.Files else DeviceChangePage.Monitor
                    touch?.play(TouchCue.Detent)
                }
                if(!compact && !assistant)Box {
                    ActionIcon("more","变更选项"){options=true}
                    WorkbenchMenu(options,{options=false},listOf(
                        WorkbenchChoice("核对文件状态",!checking && !busy && events.isNotEmpty()){verify()},
                        WorkbenchChoice("清理变更历史",!checking && !busy && events.isNotEmpty()){clear=events.first().id}
                    ),alignEnd=true)
                }
            }
            if(!compact && focus.isEmpty()){
                TabRowWithContour(changeTabs,page,
                    onTabSelected={selectedTab=DeviceChangePage.entries[it];touch?.play(TouchCue.Detent)},
                    modifier=Modifier.fillMaxWidth().padding(horizontal=12.dp).padding(bottom=10.dp),height=42.dp)
            }
        }
        if(compact)heading() else WorkspaceSurface {heading()}
        PanelExpansion(note.isNotBlank() || checking){
            Text(if(checking)"正在核对已修改的文件…" else note,Modifier.padding(horizontal=14.dp,vertical=6.dp),color=MaterialTheme.colorScheme.primary,style=workspaceMeta())
        }
        PanelSwap(mode,Modifier.weight(1f).fillMaxWidth(),direction={from,to->if(from>to)-1 else 1},fixedSize=true){shown->
            val scoped=shown==assistantPage
            val source=if(scoped)assistantFeed else feed
            val visible=source ?: emptyFeed
            LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(top=5.dp,bottom=if(compact)5.dp else LocalDockInset.current+64.dp)){
                fun rows(list:List<DeviceChange>){
                    items(list,key={it.id}){record->
                        val count=if(shown==0)byFile[record.path]?.size ?: 1 else 1
                        val status=checks[record.id] ?: record.state
                        val mark=when(record.kind){
                            "A"->"新增"
                            "D"->"删除"
                            "R"->"重命名"
                            else->"修改"
                        }
                        val subtitle=remember(record,visible,count,status){
                            val items=listOfNotNull(
                                stateName(status).ifEmpty {null},
                                if(record.undone)"已撤销" else null,
                                if(count>1)"$count 次操作" else null,
                                if(shown==0)record.path.deviceParent().deviceLabel(visible.roots)
                                else if(scoped)(reviewTool(record.author.tool)?.title ?: record.author.tool)+" · "+record.path.deviceParent().deviceLabel(visible.roots)
                                else record.sourceLabel(visible),
                                deviceDate(record.time)
                            )
                            items.joinToString(" · ")
                        }
                        fun ask(view:ChangeView){
                            // A net row can be A even if the latest individual operation was M.
                            val original=if(shown==0)events.find {it.id==record.id} else null
                            selected=ChangeRequest(original ?: record,view)
                        }
                        fun inspect(){if(record.directory)ask(ChangeView.Info) else showDiff(record)}
                        val canRead=!record.directory && record.kind!="D"
                        val mayRevert=!record.undone && record.inverse==null && record.state=="applied"
                        DeviceRow(if(record.directory)"files" else "file",record.path.substringAfterLast('/'),subtitle,compact,
                            Modifier.animateItem(),mark=mark,warning=status=="conflict" || status=="unavailable" || status=="recovered",
                            choices={
                                buildList {
                                    if(!record.directory)add(WorkbenchChoice(if(record.baselineEvent!=null)"查看净差异" else "查看当次差异"){inspect()})
                                    add(WorkbenchChoice("变更详情"){ask(ChangeView.Info)})
                                    if(record.state=="recovered")add(WorkbenchChoice("确认中断记录",!busy){ask(ChangeView.Confirm)})
                                    if(canRead){
                                        add(WorkbenchChoice("逐行归属"){ask(ChangeView.Blame)})
                                        add(WorkbenchChoice("打开当前文件"){open(record.path)})
                                    }
                                    if(shown!=pathPage && !scoped)add(WorkbenchChoice("该路径的历史"){focus=record.path})
                                    if(mayRevert)add(WorkbenchChoice("撤销这次修改",!busy){ask(ChangeView.Undo)})
                                }
                            },click=::inspect)
                    }
                }
                if(scoped && !compact && monitor!=null)item(key="monitor-collection"){
                    MonitorCollection(journal,monitor.paths,visible.roots,busy || monitor.saving,
                        monitor.add,monitor.inject,monitor.remove,open)
                }
                if(scoped)item(key="agent-activity"){AgentActivitySummary(journal,liveTurn)}
                if(source==null){
                    if(failure.isBlank())item {DeviceNotice("正在读取历史…")}
                }else if(scoped){
                    val actions=visible.records
                    if(actions.isEmpty())item {
                        if(liveTurn!=null)WorkspaceEmpty("history","本轮暂未写入文件","核验通过后，变更会自动显示在这里。")
                        else WorkspaceEmpty("files","当前对话还没有文件变更","在工作区打开目录，或从对话选择文件交给助手编辑。这里只统计助手已完成的写入。")
                    }else{
                        val round=visible.rounds[actions.first().author.turn]
                        val label=if(liveTurn!=null)"本轮写入 · 进行中" else "当前对话 · 最近写入"
                        val state=when(visible.reversed){
                            0->""
                            actions.size->"全部已撤销"
                            else->"已撤销 "+visible.reversed+" 次"
                        }
                        item(key="agent-turn"){DeviceSection(label+if(round==null)"" else " · 第 $round 轮",state)}
                        rows(actions)
                    }
                }else if(events.isEmpty() && history.net.isEmpty())item {WorkspaceEmpty("history","没有主动修改","保存文件或让助手修改后，记录将按文件和对话归集。")}
                else when(shown){
                    0->{
                        if(pending.isNotEmpty()){
                            item {DeviceSection("需要核对",pending.size.toString()+" 项")}
                            rows(pending)
                            item {DeviceSection("净变更")}
                        }
                        if(history.net.isEmpty())item {WorkspaceEmpty("check","暂无净变更","已还原的修改仍可在时间线查看。")}
                        else rows(history.net)
                    }
                    1->grouped.forEach {(thread,records)->
                        item(key="thread-"+thread){DeviceSection(history.titles[thread] ?: "手动操作",records.size.toString()+" 次")}
                        rows(records)
                    }
                    2->rows(events)
                    else->rows(byFile[focus].orEmpty())
                }
                if(visible.more && shown!=0)item {
                    WorkbenchButton({limit=(limit+240).coerceAtMost(5000)},Modifier.fillMaxWidth()){
                        Text("加载更早的记录",style=workspaceBody())
                    }
                }
            }
        }
        DialogRequest(clear){head->
            var clearing by remember {mutableStateOf(false)}
            var reason by remember {mutableStateOf("")}
            fun dismiss(){if(!clearing)clear=null}
            WorkspaceDialog(onDismissRequest=::dismiss,title="清理变更历史？",text={
                Column(verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                    Text("仅移除此项目的历史记录和私有版本，实际文件和对话会保留。清理后无法再查看这些差异、归属或撤销修改。")
                    if(reason.isNotBlank())Text(reason,color=MaterialTheme.colorScheme.error)
                }
            },confirmButton={
                WorkbenchButton({
                    if(!clearing){
                        clearing=true
                        scope.launch {
                            try{
                                val count=withContext(Dispatchers.IO){journal.clearHistory(head)}
                                clear=null
                                focus=""
                                note="已清理 "+count+" 条记录"
                                refresh++;changed()
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){reason=e.localizedMessage ?: "清理失败"}
                            finally{clearing=false}
                        }
                    }
                },enabled=!busy && !clearing && reason.isBlank()){Text(if(clearing)"清理中…" else "清理历史")}
            },dismissButton={WorkbenchButton(::dismiss,enabled=!clearing){Text("取消")}})
        }
        DialogRequest(selected){request->
            key(request){DeviceRecordDialog(journal,request,data,busy,showDiff,close={selected=null}){
                note=if(request.view==ChangeView.Confirm)"已核对并确认中断记录" else "已撤销这次修改，历史记录仍可查看"
                selected=null
                refresh++;changed()
            }}
        }
    }
}

@Composable private fun DeviceRecordDialog(journal:DeviceJournal,request:ChangeRequest,feed:ChangeFeed,busy:Boolean,
    showDiff:(DeviceChange)->Unit,close:()->Unit,done:()->Unit){
    val record=request.change
    val blame=request.view==ChangeView.Blame
    val confirm=request.view==ChangeView.Confirm
    val mutate=confirm || request.view==ChangeView.Undo
    val scope=rememberCoroutineScope()
    val touch=LocalTouch.current
    val visibility=LocalDialogVisibility.current
    var status by remember {mutableStateOf("")}
    var owners by remember {mutableStateOf(emptyList<DeviceLine>())}
    var loading by remember {mutableStateOf(true)}
    var failure by remember {mutableStateOf("")}
    var saving by remember {mutableStateOf(false)}
    LaunchedEffect(request){
        try{
            if(blame)owners=withContext(Dispatchers.IO){journal.blame(record.path)}
            else status=withContext(Dispatchers.IO){journal.status(record)}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){failure=e.localizedMessage ?: "无法检查此文件"}
        finally{loading=false}
    }
    fun inspect(id:DeviceChange){
        if(visibility==null)showDiff(id) else visibility.afterExit {showDiff(id)}
        close()
    }
    val veto=if(confirm)status!="recovered" else status in setOf("conflict","unavailable","pending","recovered")
    WorkspaceDialog(onDismissRequest={if(!saving)close()},title=request.view.label,
        text={
            if(blame){
                Column(Modifier.fillMaxWidth()){
                    DetailField("当前版本",record.path.deviceLabel(feed.roots),true)
                    when {
                        loading->Text("正在比对版本…")
                        failure.isNotBlank()->Text(failure,color=MaterialTheme.colorScheme.error)
                        owners.isEmpty()->Text("当前文件为空")
                        else->{
                            Text("点按有归属的行，查看当时的修改",Modifier.padding(vertical=8.dp),
                                style=workspaceMeta(),color=MaterialTheme.colorScheme.onSurfaceVariant)
                            LazyColumn(Modifier.heightIn(max=380.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                items(owners,key={it.number}){line->
                                    val by=line.change
                                    val colors=MaterialTheme.colorScheme
                                    val tint=when {
                                        by==null->colors.onSurfaceVariant
                                        by.author.thread.isEmpty()->colors.secondary
                                        else->colors.primary
                                    }
                                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                        .clickable(enabled=by!=null){by?.let(::inspect)}
                                        .heightIn(min=48.dp).padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically,
                                        horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                        Text(line.number.toString(),Modifier.widthIn(min=24.dp),fontFamily=FontFamily.Monospace,
                                            style=workspaceMeta(),textAlign=TextAlign.End,color=colors.onSurfaceVariant)
                                        Text(line.text.take(512),Modifier.weight(1f),fontFamily=FontFamily.Monospace,fontSize=12.sp,
                                            lineHeight=17.sp,maxLines=5,overflow=TextOverflow.Ellipsis)
                                        val label=when{
                                            by==null->"原有 / 外部"
                                            by.author.thread.isBlank()->"手动 · #"+by.id
                                            else->(feed.titles[by.author.thread] ?: "对话").take(6)+" · #"+by.id
                                        }
                                        Text(label,Modifier.widthIn(max=108.dp).background(tint.copy(alpha=.10f),RoundedCornerShape(9.dp))
                                            .padding(horizontal=8.dp,vertical=3.dp),style=workspaceMeta(),fontSize=11.sp,lineHeight=15.sp,
                                            maxLines=2,overflow=TextOverflow.Ellipsis,color=tint)
                                    }
                                }
                            }
                        }
                    }
                }
            }else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                if(record.previousPath.isNotBlank())DetailField("原位置",record.previousPath.deviceLabel(feed.roots),true)
                DetailField("位置",record.path.deviceLabel(feed.roots),true)
                DetailField("操作",record.kindName()+" · "+deviceDate(record.time)+" · #"+record.id)
                if(record.author.thread.isNotBlank())DetailField("对话",feed.titles[record.author.thread] ?: "历史对话")
                DetailField("来源",record.sourceLabel(feed))
                if(record.author.call.isNotBlank())DetailField("工具调用",record.author.call,true)
                if(record.author.batch.isNotBlank())DetailField("并行批次",record.author.batch,true)
                val detail=when {
                    loading->"正在核对当前版本…"
                    record.undone->"这次修改已经撤销"
                    status=="conflict"->"当前内容已变化，不能自动覆盖。可先查看差异。"
                    status=="unavailable"->"文件不可访问，请重新授权或连接存储设备。"
                    confirm && status=="recovered"->"操作曾意外中断。确认此记录后会重新核验文件并计入项目，不会再次写入文件。"
                    status=="recovered"->"写入曾中断，请手动核对最新内容。"
                    status=="superseded" && mutate->"后续还有修改，仅在能够安全保留后续内容时撤销。"
                    status=="superseded"->"另有更新的版本"
                    mutate->"撤销会修改实际文件，原记录将保留。确认继续？"
                    else->"已核对版本"
                }
                if(failure.isBlank())Text(detail,color=if(veto)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    style=MaterialTheme.typography.bodyMedium)
                else Text(failure,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={
            when {
                blame || record.directory && !mutate->WorkbenchButton(close){Text("关闭")}
                mutate->WorkbenchButton({
                    if(!saving){
                        saving=true
                        scope.launch {
                            try{
                                withContext(Dispatchers.IO){
                                    if(confirm)journal.confirmRecovery(record.id) else journal.undo(record.id)
                                }
                                touch?.play(TouchCue.Success)
                                done()
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){
                                failure=e.localizedMessage ?: "文件有变化，撤销已停止"
                                touch?.play(TouchCue.Failure)
                                saving=false
                            }
                        }
                    }
                },enabled=!loading && !saving && !busy && !veto && failure.isEmpty()){Text(if(saving)"处理中…" else if(confirm)"确认记录" else "撤销")}
                else->WorkbenchButton({inspect(record)}){Text("查看差异")}
            }
        },dismissButton={
            if(mutate || !blame && !record.directory)WorkbenchButton(close,enabled=!saving){Text(if(mutate)"取消" else "关闭")}
        })
}
