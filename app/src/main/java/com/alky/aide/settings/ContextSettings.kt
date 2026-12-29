package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent

internal const val contextPage = "上下文"
internal const val promptPage = "系统提示词"
internal const val toolsPage = "工具清单"
internal const val toolGrantsPage = "工具授权"

@Composable internal fun rememberPrefixReport(source: PrefixInputs): ChatPrefix? = key(source) {
    produceState<ChatPrefix?>(null) {
        value = withContext(Dispatchers.Default) { source.build() }
    }.value
}

private data class Slice(val page:String, val label:String, val count:Long, val color:Color)

@Composable internal fun ContextSettings(settings: SharedPreferences, source: PrefixInputs,
    report: ChatPrefix?, usage: ContextUsage?, slot:String, go:(String)->Unit) {
    var tab by rememberSaveable(slot){mutableStateOf("前缀预览")}
    OptionRail(listOf(RailOption("前缀预览","book"),RailOption("最后请求","chat")),tab){tab=it}
    PanelSwap(tab,Modifier.fillMaxWidth(),direction={_,to->if(to=="最后请求")1 else -1}) {page->
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(page=="最后请求")key(slot){LastRequestPanel(settings,slot)}
            else PrefixOverview(settings,source,report,usage,go)
        }
    }
}

@Composable private fun PrefixOverview(settings: SharedPreferences, source: PrefixInputs,
    report: ChatPrefix?, usage: ContextUsage?, go:(String)->Unit) {
    val endpoint by pref(settings,"url","")
    val defaultModel by pref(settings,"model","")
    val model by pref(settings,"chatModel",defaultModel)
    val local = endpoint.isBlank() || model.isBlank() || model==offlineModel
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance()<.5f
    val touch = LocalTouch.current
    fun open(page:String) {
        touch?.play(TouchCue.Detent)
        go(page)
    }
    val library = source.library
    val rows = listOf(
        Slice(promptPage,if(source.extra.isBlank())"内置规则" else "内置规则与个人指令",
            report?.systemTokens ?: 0,colors.primary),
        Slice(toolsPage,"${report?.tools?.size ?: 0} 个工具",report?.toolTokens ?: 0,
            if(dark) Color(0xff8db6ff) else Color(0xff5084de)),
        Slice(skillsPage,when {
            library.skillRevision == -1L -> "读取中"
            library.skillRevision < 0 -> "读取失败"
            !library.skillsEnabled -> "已关闭"
            readSkillTool !in source.knowledgeTools && library.skills.any { it.enabled } -> "当前不可读取"
            else -> "${report?.skills ?: 0} 条简介"
        },report?.skillTokens ?: 0,if(dark) Color(0xffcca8fb) else Color(0xff9862cb)),
        Slice(memoryPage,when {
            library.memoryRevision == -1L -> "读取中"
            library.memoryRevision < 0 -> "读取失败"
            !library.memoryEnabled -> "已关闭"
            else -> "${report?.memories ?: 0} 条记忆"
        },
            report?.memoryTokens ?: 0,if(dark) Color(0xffffc674) else Color(0xffdc8926))
    )
    val total = report?.total ?: 0
    val showShare = LocalDensity.current.fontScale<=1.12f
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal=18.dp).padding(top=15.dp,bottom=12.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(if(local)"在线配置预览" else "对话前缀",style=MaterialTheme.typography.titleMedium,
                    fontWeight=FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(source.engine.title+" · "+source.mode.title,style=MaterialTheme.typography.labelMedium,
                    color=colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(if(report==null)"计算中" else "约 %,d".format(total),fontSize=28.sp,
                    fontWeight=FontWeight.SemiBold,letterSpacing=(-.6).sp)
                Text(" tokens",color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.fillMaxWidth().height(46.dp),verticalAlignment=Alignment.CenterVertically) {
                for (slice in rows) key(slice.page) {
                    val fraction by animateFloatAsState(if(total>0)slice.count.toFloat()/total else 0f,
                        tween(320),label="前缀占比")
                    if(fraction>0f) Box(Modifier.weight(fraction).fillMaxHeight()
                        .semantics { contentDescription=slice.page+"占比，约 "+slice.count+" tokens" }
                        .clickable(role=Role.Button,onClickLabel="打开"+slice.page){open(slice.page)},
                        contentAlignment=Alignment.Center) {
                        Box(Modifier.fillMaxWidth().height(25.dp).padding(horizontal=if(fraction<.02f)0.dp else .6.dp)
                            .background(slice.color,RoundedCornerShape(5.dp)))
                    }
                }
            }
            Text((if(local)"本地助手不会发送请求。" else "")+"按普通新对话估算，不含历史、附件和本轮输入。"+
                (if(source.engine==ModelEngine.Codex)"仅统计 AIDE 提交给 Codex 的部分。" else ""),
                style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
        }
    }
    SettingsSection("前缀组成") {
        for (slice in rows) {
            BasicComponent(title=slice.page,summary=if(report==null)"…" else slice.label,
                insideMargin=PaddingValues(horizontal=18.dp,vertical=8.dp),
                role=Role.Button,onClick={open(slice.page)},
                startAction={
                    Box(Modifier.padding(end=14.dp).size(11.dp).background(
                        if(slice.count>0)slice.color else colors.onSurface.copy(alpha=.18f),CircleShape))
                },endActions={
                    if(showShare && slice.count>0){
                        val percent=100.0*slice.count/total
                        Text(if(percent<.1)"<0.1%" else "%.1f%%".format(percent),
                            style=MaterialTheme.typography.labelMedium,color=colors.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                    }
                    Text(if(slice.count==0L)"—" else "≈ %,d".format(slice.count),
                        style=MaterialTheme.typography.bodyMedium,color=colors.onSurface)
                    Spacer(Modifier.width(10.dp))
                    Glyph("right",16,tint=colors.onSurfaceVariant)
                })
        }
    }
    SettingsSection("上下文窗口") {
        if(local) {
            SettingsInfo("本地助手","联网模型的窗口容量可在选择模型后设置。","model")
        } else {
            val windows by pref(settings,"modelWindows."+chatDigest(endpoint),"{}")
            val detected = remember(model,windows) {
                runCatching { org.json.JSONObject(windows).optLong(model).takeIf { it>0 } }.getOrNull()
            }
            var capacity by pref(settings,windowKey(endpoint,model),"")
            SettingsInfo(model,usage?.let {"最近请求 · "+it.label}
                ?: detected?.let {"服务声明 · $it tokens"} ?: "尚无服务用量数据","model")
            SettingsForm {
                Field(capacity,{if(it.isEmpty() || (it.length<=10 && (it.toLongOrNull() ?: 0)>0))capacity=it},
                    "上下文容量（tokens）",keyboardType=KeyboardType.Number)
                Text("请求返回的窗口大小优先，其次使用手动值。留空跟随模型列表。",style=MaterialTheme.typography.bodySmall,
                    color=colors.onSurfaceVariant)
            }
        }
        var history by pref(settings,historyKey,"12000")
        val choices = historyLimits.map { "%,d 字符".format(it) }
        SettingsChoice("历史摘录",choices,choices[historyLimits.indexOf(historyLimit(history))],
            summary="限制附带的近期记录长度。Codex 续聊使用会话存档。") {
            history=historyLimits[choices.indexOf(it)].toString()
        }
    }
    SettingsSection("历史压缩") {
        var enabled by pref(settings,autoCompactKey,"开")
        SettingsSwitch("自动本地压缩",enabled=="开",
            summary="历史摘录达到上限时，在设备上提取要点，不额外请求模型。Codex 原生续聊独立管理。") {
            enabled=if(it)"开" else "关"
        }
        CurrentHistorySummary()
    }
}

@Composable private fun CurrentHistorySummary(){
    val owner=LocalTimeline.current ?: return
    val timeline=owner.data
    val thread=pref(timeline.prefs,"chatThread","first").value
    val record=pref(timeline.prefs,compressionKey(thread),"").value
    if(record.isBlank())return
    val transcript=pref(timeline.prefs,"chat","").value
    val info=key(timeline,thread,record){
        produceState<HistoryCompressionInfo?>(null,transcript){
            value=withContext(Dispatchers.Default){timeline.compressionInfo(transcript)}
        }.value
    } ?: return
    var expanded by remember(thread,record){mutableStateOf(false)}
    val touch=LocalTouch.current
    val method=when {info.online->"模型摘要";info.automatic->"自动摘录";else->"本地摘录"}
    BasicComponent(title="当前对话摘要",summary="$method · %,d → %,d 字符".format(info.before,info.after),
        role=Role.Button,onClick={expanded=!expanded;touch?.play(TouchCue.Detent)},
        endActions={Glyph(if(expanded)"up" else "down",16)})
    PanelExpansion(expanded){
        SettingsForm {
            SelectionContainer {
                Text(info.summary,style=MaterialTheme.typography.bodyMedium,lineHeight=22.sp)
            }
            Text("恢复后，下次使用近期原文。保留所有聊天记录，Codex 存档不变。",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            WorkbenchButton({
                if(thread==timeline.thread && !owner.busy)timeline.clearCompression()
            },Modifier.fillMaxWidth(),enabled=!owner.busy,emphasis=WorkbenchEmphasis.Secondary){
                Text("恢复原始窗口")
            }
        }
    }
}

@Composable internal fun PromptSettings(settings: SharedPreferences, report: ChatPrefix?) {
    var saved by pref(settings,promptKey,"")
    var draft by remember(saved) { mutableStateOf(saved) }
    val unsafe = remember(draft) { !safeContext(draft) }
    val focus = LocalFocusManager.current
    SettingsSection("个人指令") {
        SettingsForm {
            AideInput(draft,{ if(it.length<=4000) draft=it },Modifier.heightIn(min=92.dp),
                label="例如，使用中文并先给结论",maxLines=8,clearable=true)
            Text("随普通在线对话发送，所有项目共用。请勿填写密钥。清空后保存可恢复默认。"+
                "  "+draft.length+" / 4000",style=MaterialTheme.typography.bodySmall,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(unsafe) Text("内容疑似包含密码或密钥，请移除后保存。",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
            WorkbenchButton({ focus.clearFocus(); saved=draft.trim() },Modifier.fillMaxWidth(),
                enabled=!unsafe && saved!=draft.trim(),emphasis=WorkbenchEmphasis.Primary) {
                Text(if(saved==draft.trim() && saved.isNotEmpty())"已保存" else "保存指令")
            }
        }
    }
    SettingsSection("生效预览 · 普通新对话") {
        SettingsForm {
            SelectionContainer {
                Text(report?.instructions?.joinToString("\n\n") ?: "计算中…",
                    style=MaterialTheme.typography.bodyMedium,lineHeight=22.sp)
            }
        }
    }
}

@Composable internal fun ContextTools(report: ChatPrefix?,go:(String)->Unit) {
    var expanded by rememberSaveable { mutableStateOf("") }
    SettingsCard {
        SettingsLink("lock",toolGrantsPage,"调整工具组或单个工具的访问权限") { go(toolGrantsPage) }
        SettingsInfo("可用范围","按当前项目、模式和权限筛选。工具仍需通过执行审批。Python 自注册工具按需查询。")
    }
    SettingsSection("工具定义 · "+(report?.tools?.size ?: 0)) {
        report?.tools?.forEach { item ->
            val selected = expanded==item.name
            BasicComponent(title=item.name,summary=reviewTool(item.name)?.title,role=Role.Button,onClick={expanded=if(selected)"" else item.name},
                endActions={Glyph(if(selected)"up" else "down",16)})
            PanelExpansion(selected) {
                SettingsForm {
                    Text(item.description,style=MaterialTheme.typography.bodyMedium)
                    SelectionContainer {
                        Text(item.schema,style=MaterialTheme.typography.bodySmall,
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
