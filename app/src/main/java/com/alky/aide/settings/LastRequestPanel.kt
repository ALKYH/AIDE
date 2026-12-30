package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import java.text.DateFormat
import java.util.Date

private data class RecordedView(val time:Long,val id:String,val engine:ModelEngine,
    val data:RequestContent,val usage:ContextUsage?,val size:Int)

@Composable internal fun LastRequestPanel(settings:SharedPreferences,slot:String) {
    val ctx=LocalContext.current
    var recording by pref(settings,recordContextKey,"开")
    var confirm by remember {mutableStateOf(false)}
    val revision by LastRequests.revision.collectAsState()
    var view by remember {mutableStateOf<RecordedView?>(null)}
    var status by remember {mutableStateOf(uiString(R.string.pref_loading_243))}
    LaunchedEffect(slot,revision,recording){
        if(recording!="开"){view=null;return@LaunchedEffect}
        try {
            val r=LastRequests.load(ctx,slot)
            view=when {
                r==null -> null
                r.id==view?.id -> view?.copy(usage=r.usage)
                else -> withContext(Dispatchers.Default){
                    RecordedView(r.time,r.id,r.engine,splitRequest(r.bytes.decodeToString()),r.usage,r.bytes.size)
                }
            }
            status=uiString(R.string.pref_your_next_online_request_will_appear)
        } catch(e:CancellationException){throw e}
        catch(_:Exception){view=null;status=uiString(R.string.pref_request_unavailable_the_cache_may_have)}
    }
    val snapshot=view
    if(recording=="开"){
        if(snapshot==null) SettingsCard { SettingsInfo(uiString(R.string.pref_current_chat),status,"chat") }
        else key(snapshot.id) {
            UsageOverview(snapshot)
            RequestDetails(snapshot)
        }
    }
    SettingsSection(uiString(R.string.pref_on_device_history)) {
        SettingsSwitch(uiString(R.string.pref_keep_last_request),recording=="开",summary=uiString(R.string.pref_store_the_last_request_per_chat)){ on->
            if(on)recording="开" else confirm=true
        }
        if(snapshot!=null)SettingsAction(uiString(R.string.pref_clear_this_request),uiString(R.string.pref_keep_messages_and_model_settings)) {
            view=null
            LastRequests.clear(ctx,slot)
        }
    }
    DialogWhen(confirm){WorkspaceDialog(onDismissRequest={confirm=false},title=uiString(R.string.pref_turn_off_recording_and_clear_all),
        text={Text(uiString(R.string.pref_delete_cached_requests_for_all_projects))},
        confirmButton={WorkbenchButton({recording="关";view=null;LastRequests.clear(ctx);confirm=false}){Text(uiString(R.string.pref_turn_off_and_clear))}},
        dismissButton={WorkbenchButton({confirm=false}){Text(uiString(R.string.pref_cancel))}})}
}

private fun Long.fmt()="%,d".format(this)

@Composable private fun UsageOverview(snapshot:RecordedView) {
    val u=snapshot.usage
    val parts=u?.parts
    val prompt=parts?.prompt ?: 0L
    val cache=u?.let {CacheCoverage.from(it).rate}?.let {"%.1f%%".format(it*100)} ?: uiString(R.string.pref_not_reported)
    val colors=MaterialTheme.colorScheme
    val muted=colors.onSurfaceVariant
    val lanes=rememberRailColors().lanes
    val date=remember(snapshot.time){DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.MEDIUM).format(Date(snapshot.time))}
    SettingsCard {
        Column(Modifier.padding(horizontal=17.dp,vertical=15.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(snapshot.engine.title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(date,style=MaterialTheme.typography.labelMedium,color=muted)
            }
            Text(snapshot.data.model,style=MaterialTheme.typography.bodySmall,color=muted)
            if(u!=null){
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text((if(u.estimated)uiString(R.string.pref_about_257) else "")+u.used.fmt(),fontSize=27.sp,fontWeight=FontWeight.SemiBold)
                    Text(" tokens",style=MaterialTheme.typography.bodySmall,color=muted)
                    Spacer(Modifier.weight(1f))
                    Text(uiString(R.string.pref_cached)+cache,style=MaterialTheme.typography.bodyMedium,color=colors.primary)
                }
                if(parts!=null){
                    val segments=listOf(
                        parts.input to lanes[0],parts.cached to lanes[1],parts.output to lanes[2],
                        parts.reasoning to lanes[3],parts.other to lanes[4]
                    )
                    Row(Modifier.fillMaxWidth().height(14.dp),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                        segments.forEach { (n,color)->if(n>0) Spacer(Modifier.weight(n.toFloat())
                            .fillMaxHeight().background(color,CircleShape)) }
                    }
                    Row {
                        Metric(uiString(R.string.pref_input),prompt.fmt(),segments[0].second,Modifier.weight(1f))
                        Metric(uiString(R.string.pref_cache_hits),if(u.cacheReported)parts.cached.fmt() else "—",segments[1].second,Modifier.weight(1f))
                    }
                    Row {
                        Metric(uiString(R.string.pref_output),parts.completion.fmt(),segments[2].second,Modifier.weight(1f))
                        Metric(uiString(R.string.pref_reasoning),parts.reasoning.fmt(),segments[3].second,Modifier.weight(1f))
                    }
                    if(parts.other>0)Text(uiString(R.string.pref_other)+parts.other.fmt(),style=MaterialTheme.typography.bodySmall,color=muted)
                }
            }
            Text(when {
                u==null -> uiString(R.string.pref_waiting_for_usage_data)
                u.estimated -> uiString(R.string.pref_provider_did_not_report_usage_estimated)
                else -> uiString(R.string.pref_input_includes_cache_hits_output_includes)
            },style=MaterialTheme.typography.bodySmall,color=muted)
        }
    }
}

@Composable private fun Metric(label:String,value:String,shade:Color,modifier:Modifier) {
    Row(modifier,verticalAlignment=Alignment.CenterVertically) {
        Spacer(Modifier.size(8.dp).background(shade,CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(label,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(7.dp))
        Text(value,style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.Medium)
    }
}

@Composable private fun RequestDetails(snapshot:RecordedView) {
    val data=snapshot.data
    val distribution=remember(snapshot){data.breakdown(snapshot.usage)}
    val byteLabel=android.text.format.Formatter.formatShortFileSize(LocalContext.current,snapshot.size.toLong())
    var expanded by remember { mutableStateOf("") }
    val touch=LocalTouch.current
    fun toggle(name:String){
        touch?.play(TouchCue.Detent)
        expanded=if(expanded==name)"" else name
    }
    SettingsSection(uiString(R.string.pref_request_breakdown_estimated)) {
        RequestSection.entries.forEach { section->
            val items=data.items(section)
            val tokens=distribution.getValue(section)
            val show=expanded==section.name
            val binary=items.any { it.units==0L }
            val description=when {
                items.isEmpty() -> uiString(R.string.pref_not_sent)
                binary -> items.size.toString()+uiString(R.string.pref_items_binary_excluded)
                else -> items.size.toString()+uiString(R.string.pref_items_about)+tokens.fmt()+" tokens"
            }
            BasicComponent(title=prefLabel(section.title),summary=description,enabled=items.isNotEmpty(),
                insideMargin=PaddingValues(horizontal=18.dp,vertical=9.dp),
                startAction={Box(Modifier.padding(end=12.dp)){Glyph(section.icon,20)}},
                endActions={if(items.isNotEmpty())Glyph(if(show)"up" else "down",16)},
                onClick={if(items.isNotEmpty())toggle(section.name)})
            PanelExpansion(show && items.isNotEmpty()){RequestReader(items,section)}
        }
    }
    SettingsCard {
        BasicComponent(title=uiString(R.string.pref_raw_request_json),summary=byteLabel+uiString(R.string.pref_message_order_and_parameters_without_headers),
            onClick={toggle("json")},endActions={Glyph(if(expanded=="json")"up" else "down",16)})
        PanelExpansion(expanded=="json"){
            RequestReader(remember(data){listOf(RequestItem("JSON",data.raw,0))})
        }
    }
    Text(uiString(R.string.pref_history_includes_this_input_and_tool),
        Modifier.padding(horizontal=12.dp,vertical=5.dp),
        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Only AIDE section labels are translated. Original requests and user-defined names are verbatim. */
private fun RequestItem.displayLabel(section:RequestSection?):String {
    return when(section) {
        RequestSection.History, RequestSection.Attachments -> {
            val number=label.substringBefore(" · ","")
            if(number.toIntOrNull()!=null)number+" · "+prefLabel(label.substringAfter(" · ")) else prefLabel(label)
        }
        RequestSection.Skills -> if(label.startsWith("/"))label else prefLabel(label)
        else -> label
    }
}

@Composable private fun RequestReader(items:List<RequestItem>,section:RequestSection?=null) {
    if(items.isEmpty())return
    var index by remember(items) { mutableIntStateOf(0) }
    val item=items[index]
    val options=remember(items,section){items.mapIndexed {n,entry-> (n+1).toString()+"  "+entry.displayLabel(section)}}
    Column(Modifier.fillMaxWidth()) {
        if(items.size>1) SettingsChoice(uiString(R.string.pref_view_items),options,options[index]) { index=options.indexOf(it) }
        key(index){
            val boundaries=remember(item){requestChunks(item.text)}
            val pages=boundaries.size-1
            var page by remember {mutableIntStateOf(0)}
            if(pages>1) Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                ActionIcon("back",uiString(R.string.pref_previous_page),page>0){page--}
                Text((page+1).toString()+" / "+pages,style=MaterialTheme.typography.bodySmall)
                val slider=remember(pages){androidx.compose.material3.SliderState(0f,0,0f..(pages-1).toFloat())}
                slider.value=page.toFloat()
                androidx.compose.material3.Slider(state=slider,
                    onValueChange={ page=(it+.5f).toInt().coerceIn(0,pages-1) },
                    modifier=Modifier.weight(1f).padding(horizontal=6.dp))
                ActionIcon("right",uiString(R.string.pref_next_page),page<pages-1){page++}
            }
            SettingsForm {
                if(items.size==1)Text(item.displayLabel(section),color=MaterialTheme.colorScheme.primary,
                    style=MaterialTheme.typography.labelMedium)
                key(page) {
                    SelectionContainer {
                        Text(item.text.substring(boundaries[page],boundaries[page+1]),
                            style=MaterialTheme.typography.bodySmall,lineHeight=20.sp)
                    }
                }
            }
        }
    }
}
