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
    PreferenceRail(listOf(RailOption("前缀预览","book"),RailOption("最后请求","chat")),tab){tab=it}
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
        Slice(promptPage,if(source.extra.isBlank())uiString(R.string.pref_built_in_rules) else uiString(R.string.pref_built_in_rules_and_instructions),
            report?.systemTokens ?: 0,colors.primary),
        Slice(toolsPage,uiString(R.string.pref_tools_72, report?.tools?.size ?: 0),report?.toolTokens ?: 0,
            if(dark) Color(0xff8db6ff) else Color(0xff5084de)),
        Slice(skillsPage,when {
            library.skillRevision == -1L -> uiString(R.string.pref_loading)
            library.skillRevision < 0 -> uiString(R.string.pref_failed_to_load)
            !library.skillsEnabled -> uiString(R.string.pref_off)
            readSkillTool !in source.knowledgeTools && library.skills.any { it.enabled } -> uiString(R.string.pref_unavailable)
            else -> uiString(R.string.pref_skill_summaries, report?.skills ?: 0)
        },report?.skillTokens ?: 0,if(dark) Color(0xffcca8fb) else Color(0xff9862cb)),
        Slice(memoryPage,when {
            library.memoryRevision == -1L -> uiString(R.string.pref_loading)
            library.memoryRevision < 0 -> uiString(R.string.pref_failed_to_load)
            !library.memoryEnabled -> uiString(R.string.pref_off)
            else -> uiString(R.string.pref_memories, report?.memories ?: 0)
        },
            report?.memoryTokens ?: 0,if(dark) Color(0xffffc674) else Color(0xffdc8926))
    )
    val total = report?.total ?: 0
    val showShare = LocalDensity.current.fontScale<=1.12f
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal=18.dp).padding(top=15.dp,bottom=12.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(if(local)uiString(R.string.pref_online_configuration) else uiString(R.string.pref_chat_prefix),style=MaterialTheme.typography.titleMedium,
                    fontWeight=FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(source.engine.title+" · "+chatLabel(source.mode.title),style=MaterialTheme.typography.labelMedium,
                    color=colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(if(report==null)uiString(R.string.pref_calculating) else uiString(R.string.pref_about, total),fontSize=28.sp,
                    fontWeight=FontWeight.SemiBold,letterSpacing=(-.6).sp)
                Text(" tokens",color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.fillMaxWidth().height(46.dp),verticalAlignment=Alignment.CenterVertically) {
                for (slice in rows) key(slice.page) {
                    val fraction by animateFloatAsState(if(total>0)slice.count.toFloat()/total else 0f,
                        tween(320),label="前缀占比")
                    if(fraction>0f) Box(Modifier.weight(fraction).fillMaxHeight()
                        .semantics { contentDescription=uiString(R.string.pref_context_share, prefLabel(slice.page), slice.count) }
                        .clickable(role=Role.Button,onClickLabel=uiString(R.string.pref_context_open_section, prefLabel(slice.page))){open(slice.page)},
                        contentAlignment=Alignment.Center) {
                        Box(Modifier.fillMaxWidth().height(25.dp).padding(horizontal=if(fraction<.02f)0.dp else .6.dp)
                            .background(slice.color,RoundedCornerShape(5.dp)))
                    }
                }
            }
            Text((if(local)uiString(R.string.pref_the_local_assistant_runs_offline) else "")+uiString(R.string.pref_estimate_for_a_new_chat_excluding)+
                (if(source.engine==ModelEngine.Codex)uiString(R.string.pref_only_includes_data_aide_sends_to) else ""),
                style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
        }
    }
    SettingsSection(uiString(R.string.pref_prefix_breakdown)) {
        for (slice in rows) {
            BasicComponent(title=prefLabel(slice.page),summary=if(report==null)"…" else slice.label,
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
    SettingsSection(uiString(R.string.pref_context_window)) {
        if(local) {
            SettingsInfo(uiString(R.string.pref_local_assistant),uiString(R.string.pref_select_an_online_model_to_set),"model")
        } else {
            val windows by pref(settings,"modelWindows."+chatDigest(endpoint),"{}")
            val detected = remember(model,windows) {
                runCatching { org.json.JSONObject(windows).optLong(model).takeIf { it>0 } }.getOrNull()
            }
            var capacity by pref(settings,windowKey(endpoint,model),"")
            SettingsInfo(model,usage?.let {uiString(R.string.pref_last_request_92)+it.label}
                ?: detected?.let {uiString(R.string.pref_provider_limit_tokens, it)} ?: uiString(R.string.pref_no_usage_data_yet),"model")
            SettingsForm {
                Field(capacity,{if(it.isEmpty() || (it.length<=10 && (it.toLongOrNull() ?: 0)>0))capacity=it},
                    uiString(R.string.pref_context_limit_tokens),keyboardType=KeyboardType.Number)
                Text(uiString(R.string.pref_the_reported_limit_takes_priority_leave),style=MaterialTheme.typography.bodySmall,
                    color=colors.onSurfaceVariant)
            }
        }
        var history by pref(settings,historyKey,"12000")
        val choices = historyLimits.map { uiString(R.string.pref_characters, it) }
        SettingsChoice(uiString(R.string.pref_recent_history),choices,choices[historyLimits.indexOf(historyLimit(history))],
            summary=uiString(R.string.pref_limit_recent_history_codex_resumes_from)) {
            history=historyLimits[choices.indexOf(it)].toString()
        }
    }
    SettingsSection(uiString(R.string.pref_history_compression)) {
        var enabled by pref(settings,autoCompactKey,"开")
        SettingsSwitch(uiString(R.string.pref_compress_locally),enabled=="开",
            summary=uiString(R.string.pref_summarize_locally_at_the_limit_without)) {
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
    val method=when {info.online->uiString(R.string.pref_model_summary);info.automatic->uiString(R.string.pref_automatic_excerpt);else->uiString(R.string.pref_local_excerpt)}
    BasicComponent(title=uiString(R.string.pref_chat_summary),summary=uiString(R.string.pref_characters_107, method, info.before, info.after),
        role=Role.Button,onClick={expanded=!expanded;touch?.play(TouchCue.Detent)},
        endActions={Glyph(if(expanded)"up" else "down",16)})
    PanelExpansion(expanded){
        SettingsForm {
            SelectionContainer {
                Text(info.summary,style=MaterialTheme.typography.bodyMedium,lineHeight=22.sp)
            }
            Text(uiString(R.string.pref_use_the_original_recent_messages_next),
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            WorkbenchButton({
                if(thread==timeline.thread && !owner.busy)timeline.clearCompression()
            },Modifier.fillMaxWidth(),enabled=!owner.busy,emphasis=WorkbenchEmphasis.Secondary){
                Text(uiString(R.string.pref_restore_original_context))
            }
        }
    }
}

@Composable internal fun PromptSettings(settings: SharedPreferences, report: ChatPrefix?) {
    var saved by pref(settings,promptKey,"")
    var draft by remember(saved) { mutableStateOf(saved) }
    val unsafe = remember(draft) { !safeContext(draft) }
    val focus = LocalFocusManager.current
    SettingsSection(uiString(R.string.pref_custom_instructions)) {
        SettingsForm {
            AideInput(draft,{ if(it.length<=4000) draft=it },Modifier.heightIn(min=92.dp),
                label=uiString(R.string.pref_for_example_lead_with_the_conclusion),maxLines=8,clearable=true)
            Text(uiString(R.string.pref_sent_with_online_chats_across_projects)+
                "  "+draft.length+" / 4000",style=MaterialTheme.typography.bodySmall,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(unsafe) Text(uiString(R.string.pref_remove_possible_passwords_or_keys_before),
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
            WorkbenchButton({ focus.clearFocus(); saved=draft.trim() },Modifier.fillMaxWidth(),
                enabled=!unsafe && saved!=draft.trim(),emphasis=WorkbenchEmphasis.Primary) {
                Text(if(saved==draft.trim() && saved.isNotEmpty())uiString(R.string.pref_saved) else uiString(R.string.pref_save_instructions))
            }
        }
    }
    SettingsSection(uiString(R.string.pref_preview_for_a_new_chat)) {
        SettingsForm {
            SelectionContainer {
                Text(report?.instructions?.joinToString("\n\n") ?: uiString(R.string.pref_calculating_117),
                    style=MaterialTheme.typography.bodyMedium,lineHeight=22.sp)
            }
        }
    }
}

@Composable internal fun ContextTools(report: ChatPrefix?,go:(String)->Unit) {
    var expanded by rememberSaveable { mutableStateOf("") }
    SettingsCard {
        SettingsLink("lock",prefLabel(toolGrantsPage),uiString(R.string.pref_manage_groups_and_individual_tools)) { go(toolGrantsPage) }
        SettingsInfo(uiString(R.string.pref_available_tools),uiString(R.string.pref_filtered_by_project_mode_and_permissions))
    }
    SettingsSection(uiString(R.string.pref_tool_definitions)+(report?.tools?.size ?: 0)) {
        report?.tools?.forEach { item ->
            val selected = expanded==item.name
            BasicComponent(title=item.name,summary=reviewTool(item.name)?.title?.let(::chatLabel),role=Role.Button,onClick={expanded=if(selected)"" else item.name},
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
