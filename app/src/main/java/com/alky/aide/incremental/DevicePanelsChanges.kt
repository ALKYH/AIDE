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
    val impactSummary get()=listOfNotNull(
        uiString(R.string.work_file_count, byFile.size-directories),
        if(directories>0)uiString(R.string.work_folders, directories) else null,
        uiString(R.string.work_action_count, records.size)
    ).joinToString(" · ")
}
private val emptyFeed=ChangeFeed(emptyList(),emptyList(),emptyMap(),emptyMap(),emptyMap(),false)

private fun SharedPreferences.describeThread(thread:String,rounds:MutableMap<String,Int>):String{
    if(thread.isEmpty())return uiString(R.string.work_manual)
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
    return first?.takeIf {it.isNotEmpty()} ?: uiString(R.string.work_chat)+thread.take(6)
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
    val names=if(live!=null && thread!=null)mapOf(thread to uiString(R.string.work_current_chat))
        else records.map {it.author.thread}.distinct().associateWith {files.ws.preferences.describeThread(it,rounds)}
    return ChangeFeed(records,net,runCatching {files.list("").associate {it.path to it.displayName()}}.getOrDefault(emptyMap()),names,rounds,more,live)
}

private fun DeviceChange.kindName()=when {
    inverse!=null->uiString(R.string.work_undo)
    kind=="A"->uiString(R.string.work_create_action)
    kind=="D"->uiString(R.string.work_delete)
    kind=="R"->uiString(R.string.work_move)
    else->uiString(R.string.work_edit)
}
private fun stateName(state:String)=when(state){
    "conflict"->uiString(R.string.work_version_conflict)
    "unavailable"->uiString(R.string.work_location_unavailable_state)
    "recovered"->uiString(R.string.work_interrupted_check_needed)
    "superseded"->uiString(R.string.work_newer_version)
    "pending"->uiString(R.string.work_writing)
    else->""
}
private fun DeviceChange.sourceLabel(feed:ChangeFeed):String{
    if(inverse!=null)return uiString(R.string.work_undo_prefix)+inverse
    val who=author
    val label=reviewTool(who.tool)?.title?.let {chatLabel(it)} ?: workLabel(who.tool)
    if(who.thread.isEmpty() || who.turn.isEmpty())return label
    val round=feed.rounds[who.turn]
    val id=when{who.turn==feed.liveTurn->uiString(R.string.work_this_turn);round==null->"#"+who.turn.take(6);else->uiString(R.string.work_turn_number, round)}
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
        catch(e:Exception){failure=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_load_changes)}
    }
    val current=if(assistant)assistantFeed else feed
    val data=current ?: emptyFeed
    val back=rememberBackPreview(!compact && active && selected==null && clear==null){if(focus.isNotBlank())focus="" else editor()}
    Column(modifier.fillMaxSize().backPreview(back)){
        if(failure.isNotBlank())DeviceRetry(uiString(R.string.work_reload),failure){refresh++}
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
            current==null->if(failure.isBlank())uiString(R.string.work_loading_history) else uiString(R.string.work_could_not_read_history)
            assistant->(if(liveTurn!=null)uiString(R.string.work_current_writes) else uiString(R.string.work_latest))+data.impactSummary
            else->listOfNotNull(
                uiString(R.string.work_net_change_count, history.net.size),
                grouped.keys.count {it.isNotBlank()}.takeIf {it>0}?.let {uiString(R.string.work_chats, it)},
                grouped[""]?.size?.let {uiString(R.string.work_manual_change_count, it)}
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
                        note=if(issues>0)uiString(R.string.work_review_required_see_change_details, issues) else uiString(R.string.work_net_changes_checked, results.size)
                        if(pending.isNotEmpty())refresh++
                    }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){failure=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_check_failed)}
                finally{checking=false}
            }
        }
        val heading:@Composable ()->Unit={
            val actions:@Composable RowScope.()->Unit={
                if(focus.isNotBlank())ActionIcon("back",uiString(R.string.work_back_to_all_changes)){focus=""}
                ActionIcon("refresh",uiString(R.string.work_refresh_project_changes),!checking){refresh++;note=""}
                if(compact && focus.isEmpty())ActionIcon(if(assistant)"diff" else "history",if(assistant)uiString(R.string.work_back_to_all_changes) else uiString(R.string.work_view_tracked_changes)){
                    selectedTab=if(assistant)DeviceChangePage.Files else DeviceChangePage.Monitor
                    touch?.play(TouchCue.Detent)
                }
                if(!compact && !assistant)Box {
                    ActionIcon("more",uiString(R.string.work_change_options)){options=true}
                    WorkbenchMenu(options,{options=false},listOf(
                        WorkbenchChoice(uiString(R.string.work_check_file_status),!checking && !busy && events.isNotEmpty()){verify()},
                        WorkbenchChoice(uiString(R.string.work_clear_change_history),!checking && !busy && events.isNotEmpty()){clear=events.first().id}
                    ),alignEnd=true)
                }
            }
            // The directory sheet already owns the title and expansion button.
            if(compact && focus.isEmpty()){
                Row(Modifier.fillMaxWidth().padding(start=WorkbenchGutter,end=4.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(summary,Modifier.weight(1f),style=workspaceMeta(),color=MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                    actions()
                }
            }else WorkspacePanelHeader(
                when{assistant->uiString(R.string.work_change_monitor);focus.isEmpty()->uiString(R.string.work_project_changes);else->focus.substringAfterLast('/')},
                if(focus.isEmpty())summary else focus.deviceParent().deviceLabel(data.roots),
                icon=if(assistant)"history" else if(focus.isEmpty())"diff" else "file",actions=actions)
            if(!compact && focus.isEmpty()){
                TabRowWithContour(changeTabs.map(::workLabel),page,colors=workspaceTabs(),
                    onTabSelected={selectedTab=DeviceChangePage.entries[it];touch?.play(TouchCue.Detent)},
                    modifier=Modifier.fillMaxWidth().padding(horizontal=12.dp).padding(bottom=10.dp),height=42.dp)
            }
        }
        if(compact)heading() else WorkspaceSurface {heading()}
        PanelExpansion(note.isNotBlank() || checking){
            Text(if(checking)uiString(R.string.work_checking_modified_files) else note,Modifier.padding(horizontal=14.dp,vertical=6.dp),color=MaterialTheme.colorScheme.primary,style=workspaceMeta())
        }
        PanelSwap(mode,Modifier.weight(1f).fillMaxWidth(),direction={from,to->if(from>to)-1 else 1},fixedSize=true){shown->
            val scoped=shown==assistantPage
            val source=if(scoped)assistantFeed else feed
            val visible=source ?: emptyFeed
            LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(start=if(compact)WorkbenchGutter else 0.dp,end=if(compact)WorkbenchGutter else 0.dp,
                top=if(compact)0.dp else 8.dp,bottom=if(compact)5.dp else LocalDockInset.current+64.dp)){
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
                                if(record.undone)uiString(R.string.work_undone) else null,
                                if(count>1)uiString(R.string.work_action_count, count) else null,
                                if(shown==0)record.path.deviceParent().deviceLabel(visible.roots)
                                else if(scoped)(reviewTool(record.author.tool)?.title?.let {chatLabel(it)} ?: workLabel(record.author.tool))+" · "+record.path.deviceParent().deviceLabel(visible.roots)
                                else record.sourceLabel(visible),
                                if(!scoped)deviceDate(record.time) else null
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
                            Modifier.animateItem(),mark=mark,stamp=if(scoped)deviceDate(record.time) else "",warning=status=="conflict" || status=="unavailable" || status=="recovered",
                            choices={
                                buildList {
                                    if(!record.directory)add(WorkbenchChoice(if(record.baselineEvent!=null)uiString(R.string.work_view_net_diff) else uiString(R.string.work_view_this_diff)){inspect()})
                                    add(WorkbenchChoice(uiString(R.string.work_change_details)){ask(ChangeView.Info)})
                                    if(record.state=="recovered")add(WorkbenchChoice(uiString(R.string.work_verify_interrupted_entry),!busy){ask(ChangeView.Confirm)})
                                    if(canRead){
                                        add(WorkbenchChoice(uiString(R.string.work_line_history)){ask(ChangeView.Blame)})
                                        add(WorkbenchChoice(uiString(R.string.work_open_file)){open(record.path)})
                                    }
                                    if(shown!=pathPage && !scoped)add(WorkbenchChoice(uiString(R.string.work_path_history)){focus=record.path})
                                    if(mayRevert)add(WorkbenchChoice(uiString(R.string.work_undo_this_change),!busy){ask(ChangeView.Undo)})
                                }
                            },click=::inspect)
                    }
                }
                if(scoped)item(key="monitor-overview"){
                    if(compact)AgentActivitySummary(journal,liveTurn)
                    else WorkspaceSurface(Modifier.animateItem()){
                        if(monitor!=null)MonitorCollection(journal,monitor.paths,visible.roots,busy || monitor.saving,
                            monitor.add,monitor.inject,monitor.remove,open)
                        AgentActivitySummary(journal,liveTurn,divider=monitor!=null)
                    }
                }
                if(source==null){
                    if(failure.isBlank())item {DeviceNotice(uiString(R.string.work_loading_history))}
                }else if(scoped){
                    val actions=visible.records
                    if(actions.isEmpty())item {
                        if(liveTurn!=null)WorkspaceEmpty("history",uiString(R.string.work_no_writes_this_turn),uiString(R.string.work_verified_changes_appear_here))
                        else WorkspaceEmpty("files",uiString(R.string.work_no_file_changes_in_this_chat),uiString(R.string.work_open_a_folder_or_select_files))
                    }else{
                        val round=visible.rounds[actions.first().author.turn]
                        val label=if(liveTurn!=null)uiString(R.string.work_this_turn_in_progress) else uiString(R.string.work_current_chat_latest_writes)
                        val state=when(visible.reversed){
                            0->""
                            actions.size->uiString(R.string.work_all_undone)
                            else->uiString(R.string.work_undo_count, visible.reversed)
                        }
                        item(key="agent-turn"){DeviceSection(label+if(round==null)"" else uiString(R.string.work_turn_suffix, round),state)}
                        rows(actions)
                    }
                }else if(events.isEmpty() && history.net.isEmpty())item {WorkspaceEmpty("history",uiString(R.string.work_no_edits_yet),uiString(R.string.work_saved_changes_are_grouped_by_file))}
                else when(shown){
                    0->{
                        if(pending.isNotEmpty()){
                            item {DeviceSection(uiString(R.string.work_review_needed),uiString(R.string.work_item_count, pending.size))}
                            rows(pending)
                            item {DeviceSection(uiString(R.string.work_net_changes_label))}
                        }
                        if(history.net.isEmpty())item {WorkspaceEmpty("check",uiString(R.string.work_no_net_changes),uiString(R.string.work_see_the_timeline_for_reverted_changes))}
                        else rows(history.net)
                    }
                    1->grouped.forEach {(thread,records)->
                        item(key="thread-"+thread){DeviceSection(history.titles[thread] ?: uiString(R.string.work_manual),uiString(R.string.work_action_count, records.size))}
                        rows(records)
                    }
                    2->rows(events)
                    else->rows(byFile[focus].orEmpty())
                }
                if(visible.more && shown!=0)item {
                    WorkbenchButton({limit=(limit+240).coerceAtMost(5000)},Modifier.fillMaxWidth()){
                        Text(uiString(R.string.work_load_earlier_entries),style=workspaceBody())
                    }
                }
            }
        }
        DialogRequest(clear){head->
            var clearing by remember {mutableStateOf(false)}
            var reason by remember {mutableStateOf("")}
            fun dismiss(){if(!clearing)clear=null}
            WorkspaceDialog(onDismissRequest=::dismiss,title=uiString(R.string.work_clear_history_question),text={
                Column(verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
                    Text(uiString(R.string.work_deletes_this_project_s_history_and))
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
                                note=uiString(R.string.work_entries_removed, count)
                                refresh++;changed()
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){reason=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_clear_history)}
                            finally{clearing=false}
                        }
                    }
                },enabled=!busy && !clearing && reason.isBlank()){Text(if(clearing)uiString(R.string.work_clearing) else uiString(R.string.work_clear_history))}
            },dismissButton={WorkbenchButton(::dismiss,enabled=!clearing){Text(uiString(R.string.work_cancel))}})
        }
        DialogRequest(selected){request->
            key(request){DeviceRecordDialog(journal,request,data,busy,showDiff,close={selected=null}){
                note=if(request.view==ChangeView.Confirm)uiString(R.string.work_interrupted_entry_verified) else uiString(R.string.work_change_undone_history_kept)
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
        catch(e:Exception){failure=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_could_not_check_file)}
        finally{loading=false}
    }
    fun inspect(id:DeviceChange){
        if(visibility==null)showDiff(id) else visibility.afterExit {showDiff(id)}
        close()
    }
    val veto=if(confirm)status!="recovered" else status in setOf("conflict","unavailable","pending","recovered")
    WorkspaceDialog(onDismissRequest={if(!saving)close()},title=workLabel(request.view.label),
        text={
            if(blame){
                Column(Modifier.fillMaxWidth()){
                    DetailField(uiString(R.string.work_current_version),record.path.deviceLabel(feed.roots),true)
                    when {
                        loading->Text(uiString(R.string.work_comparing_versions))
                        failure.isNotBlank()->Text(failure,color=MaterialTheme.colorScheme.error)
                        owners.isEmpty()->Text(uiString(R.string.work_empty_file))
                        else->{
                            Text(uiString(R.string.work_tap_an_attributed_line_to_view),Modifier.padding(vertical=8.dp),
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
                                            by==null->uiString(R.string.work_original_external)
                                            by.author.thread.isBlank()->uiString(R.string.work_manual_prefix)+by.id
                                            else->(feed.titles[by.author.thread] ?: uiString(R.string.work_chat_label)).take(6)+" · #"+by.id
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
                if(record.previousPath.isNotBlank())DetailField(uiString(R.string.work_previous_location),record.previousPath.deviceLabel(feed.roots),true)
                DetailField(uiString(R.string.work_location),record.path.deviceLabel(feed.roots),true)
                DetailField(uiString(R.string.work_action),record.kindName()+" · "+deviceDate(record.time)+" · #"+record.id)
                if(record.author.thread.isNotBlank())DetailField(uiString(R.string.work_chat_label),feed.titles[record.author.thread] ?: uiString(R.string.work_past_chat))
                DetailField(uiString(R.string.work_source),record.sourceLabel(feed))
                if(record.author.call.isNotBlank())DetailField(uiString(R.string.work_tool_call),record.author.call,true)
                if(record.author.batch.isNotBlank())DetailField(uiString(R.string.work_batch),record.author.batch,true)
                val detail=when {
                    loading->uiString(R.string.work_checking_version)
                    record.undone->uiString(R.string.work_already_undone)
                    status=="conflict"->uiString(R.string.work_file_changed_review_the_diff_before)
                    status=="unavailable"->uiString(R.string.work_grant_access_again_or_reconnect_the)
                    confirm && status=="recovered"->uiString(R.string.work_check_and_record_this_interrupted_operation)
                    status=="recovered"->uiString(R.string.work_write_interrupted_check_the_latest_version)
                    status=="superseded" && mutate->uiString(R.string.work_undo_only_if_later_changes_can)
                    status=="superseded"->uiString(R.string.work_newer_version_available)
                    mutate->uiString(R.string.work_undo_changes_to_the_file_the)
                    else->uiString(R.string.work_version_verified)
                }
                if(failure.isBlank())Text(detail,color=if(veto)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    style=MaterialTheme.typography.bodyMedium)
                else Text(failure,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={
            when {
                blame || record.directory && !mutate->WorkbenchButton(close){Text(uiString(R.string.work_close))}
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
                                failure=e.localizedMessage?.let(::workError) ?: uiString(R.string.work_file_changed_undo_stopped)
                                touch?.play(TouchCue.Failure)
                                saving=false
                            }
                        }
                    }
                },enabled=!loading && !saving && !busy && !veto && failure.isEmpty()){Text(if(saving)uiString(R.string.work_working) else if(confirm)uiString(R.string.work_confirm_entry) else uiString(R.string.work_undo))}
                else->WorkbenchButton({inspect(record)}){Text(uiString(R.string.work_view_diff))}
            }
        },dismissButton={
            if(mutate || !blame && !record.directory)WorkbenchButton(close,enabled=!saving){Text(if(mutate)uiString(R.string.work_cancel) else uiString(R.string.work_close))}
        })
}
