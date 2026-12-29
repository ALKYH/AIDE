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
    var status by remember {mutableStateOf("正在读取…")}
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
            status="此对话还没有可用记录。下一次在线请求发送后会在这里显示。"
        } catch(e:CancellationException){throw e}
        catch(_:Exception){view=null;status="无法读取最近请求。缓存可能已失效，或正文超过 32 MiB。"}
    }
    val snapshot=view
    if(recording=="开"){
        if(snapshot==null) SettingsCard { SettingsInfo("当前对话",status,"chat") }
        else key(snapshot.id) {
            UsageOverview(snapshot)
            RequestDetails(snapshot)
        }
    }
    SettingsSection("本机记录") {
        SettingsSwitch("保留最后请求",recording=="开",summary="每个对话仅保留最后一次请求，包含附件和工具返回。正文加密缓存在本机，关闭后清除全部记录。"){ on->
            if(on)recording="开" else confirm=true
        }
        if(snapshot!=null)SettingsAction("清除此对话的记录","保留聊天消息和模型设置") {
            view=null
            LastRequests.clear(ctx,slot)
        }
    }
    DialogWhen(confirm){WorkspaceDialog(onDismissRequest={confirm=false},title="关闭记录并清除全部请求？",
        text={Text("会删除本机所有项目的请求缓存，已有聊天和用量统计保留。")},
        confirmButton={WorkbenchButton({recording="关";view=null;LastRequests.clear(ctx);confirm=false}){Text("关闭并清除")}},
        dismissButton={WorkbenchButton({confirm=false}){Text("取消")}})}
}

private fun Long.fmt()="%,d".format(this)

@Composable private fun UsageOverview(snapshot:RecordedView) {
    val u=snapshot.usage
    val parts=u?.parts
    val prompt=parts?.prompt ?: 0L
    val cache=u?.let {CacheCoverage.from(it).rate}?.let {"%.1f%%".format(it*100)} ?: "未报告"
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
                    Text((if(u.estimated)"约 " else "")+u.used.fmt(),fontSize=27.sp,fontWeight=FontWeight.SemiBold)
                    Text(" tokens",style=MaterialTheme.typography.bodySmall,color=muted)
                    Spacer(Modifier.weight(1f))
                    Text("命中 "+cache,style=MaterialTheme.typography.bodyMedium,color=colors.primary)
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
                        Metric("输入",prompt.fmt(),segments[0].second,Modifier.weight(1f))
                        Metric("缓存命中",if(u.cacheReported)parts.cached.fmt() else "—",segments[1].second,Modifier.weight(1f))
                    }
                    Row {
                        Metric("输出",parts.completion.fmt(),segments[2].second,Modifier.weight(1f))
                        Metric("推理",parts.reasoning.fmt(),segments[3].second,Modifier.weight(1f))
                    }
                    if(parts.other>0)Text("未分类 "+parts.other.fmt(),style=MaterialTheme.typography.bodySmall,color=muted)
                }
            }
            Text(when {
                u==null -> "暂未收到本次请求的用量回执。"
                u.estimated -> "服务未返回用量，按文本估算。"
                else -> "输入含缓存命中，输出含推理。"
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
    SettingsSection("请求内容 · 分段估算") {
        RequestSection.entries.forEach { section->
            val items=data.items(section)
            val tokens=distribution.getValue(section)
            val show=expanded==section.name
            val binary=items.any { it.units==0L }
            val description=when {
                items.isEmpty() -> "未发送"
                binary -> items.size.toString()+" 项 · 二进制不估算"
                else -> items.size.toString()+" 项 · 约 "+tokens.fmt()+" tokens"
            }
            BasicComponent(title=section.title,summary=description,enabled=items.isNotEmpty(),
                insideMargin=PaddingValues(horizontal=18.dp,vertical=9.dp),
                startAction={Box(Modifier.padding(end=12.dp)){Glyph(section.icon,20)}},
                endActions={if(items.isNotEmpty())Glyph(if(show)"up" else "down",16)},
                onClick={if(items.isNotEmpty())toggle(section.name)})
            PanelExpansion(show && items.isNotEmpty()){RequestReader(items)}
        }
    }
    SettingsCard {
        BasicComponent(title="原始请求 JSON",summary=byteLabel+" · 保留消息顺序和完整参数，不含请求头",
            onClick={toggle("json")},endActions={Glyph(if(expanded=="json")"up" else "down",16)})
        PanelExpansion(expanded=="json"){
            RequestReader(remember(data){listOf(RequestItem("JSON",data.raw,0))})
        }
    }
    Text("历史消息含本次输入与工具交互。纯文本按输入量及各段文本占比估算，缓存命中仅按请求统计。",
        Modifier.padding(horizontal=12.dp,vertical=5.dp),
        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable private fun RequestReader(items:List<RequestItem>) {
    if(items.isEmpty())return
    var index by remember { mutableIntStateOf(0) }
    val item=items[index]
    val options=remember(items){items.mapIndexed {n,entry-> (n+1).toString()+"  "+entry.label}}
    Column(Modifier.fillMaxWidth()) {
        if(items.size>1) SettingsChoice("查看条目",options,options[index]) { index=options.indexOf(it) }
        key(index){
            val boundaries=remember(item){requestChunks(item.text)}
            val pages=boundaries.size-1
            var page by remember {mutableIntStateOf(0)}
            if(pages>1) Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                ActionIcon("back","上一页原文",page>0){page--}
                Text((page+1).toString()+" / "+pages,style=MaterialTheme.typography.bodySmall)
                val slider=remember(pages){androidx.compose.material3.SliderState(0f,0,0f..(pages-1).toFloat())}
                slider.value=page.toFloat()
                androidx.compose.material3.Slider(state=slider,
                    onValueChange={ page=(it+.5f).toInt().coerceIn(0,pages-1) },
                    modifier=Modifier.weight(1f).padding(horizontal=6.dp))
                ActionIcon("right","下一页原文",page<pages-1){page++}
            }
            SettingsForm {
                if(items.size==1)Text(item.label,color=MaterialTheme.colorScheme.primary,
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
