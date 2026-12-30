package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

internal const val reviewPage="工具安全审查"
internal const val reviewOverridesPage="单项工具规则"
internal const val reviewLogPage="审查记录"

@Composable internal fun ToolReviewSettings(settings:SharedPreferences,page:String,go:(String)->Unit){
    var raw by pref(settings,ToolReviewPolicy.key,"")
    var log by pref(settings,ReviewEntry.key,"")
    val policy=remember(raw){ToolReviewPolicy.decode(raw)}
    val entries=remember(log){ReviewEntry.entries(log)}
    if(page==reviewLogPage){
        ReviewHistory(entries){log=""}
        return
    }
    val gate=LocalReviewGate.current
    fun save(next:ToolReviewPolicy){
        if(next.mode!=ReviewMode.Standard || policy.invalid)gate?.setDefault(ExecutionAccess.Restricted)
        raw=next.encode()
    }
    var restore by remember {mutableStateOf(false)}
    var editing by remember {mutableStateOf<String?>(null)}
    if(policy.invalid){
        SettingsSection(uiString(R.string.pref_review_paused)){
            SettingsInfo(uiString(R.string.pref_cannot_read_security_rules),uiString(R.string.pref_tools_blocked_restore_defaults_and_retry),"lock")
        }
    }else if(page==reviewOverridesPage){
        ReviewOverrides(policy,::save)
        return
    }else{
        SettingsSection(uiString(R.string.pref_execution_permissions)){
            ExecutionAccessPicker(settingsPage=true)
            var packages by pref(settings,"execution.packages","off")
            SettingsSwitch(uiString(R.string.pref_manage_external_termux_packages),packages=="on",summary=uiString(R.string.pref_check_versions_and_install_missing_tools)){packages=if(it)"on" else "off"}
            var terminal by pref(settings,"execution.terminal","off")
            SettingsSwitch(uiString(R.string.pref_allow_built_in_bash),terminal=="on",summary=uiString(R.string.pref_off_by_default_commands_can_access)){terminal=if(it)"on" else "off"}
        }
        LocalConversationGrants.current?.let {grants->
            val scopes=grants.scopes
            if(scopes.isNotEmpty())SettingsSection(uiString(R.string.pref_chat_permissions)){
                for(scope in scopes)key(scope){
                    SettingsAction(uiString(R.string.pref_revoke)+chatLabel(scope.title),if(scope.path==null)chatLabel(scope.summary) else scope.summary){grants.revoke(scope)}
                }
                if(scopes.size>1)SettingsAction(uiString(R.string.pref_revoke_all_permissions),uiString(R.string.pref_applies_to_future_requests_only)){grants.clear()}
            }
        }
        SettingsSection(uiString(R.string.pref_tool_calls)){
            SettingsChoice(uiString(R.string.pref_rules),ReviewMode.entries.map {it.label},policy.mode.label,chatLabel(policy.mode.help),optionLabel=::chatLabel){choice->
                save(policy.copy(mode=ReviewMode.entries.first {it.label==choice}))
            }
            SettingsLink("settings",prefLabel(reviewOverridesPage),if(policy.tools.isEmpty())uiString(R.string.pref_all_follow_default_rules) else
                uiString(R.string.pref_review_override_counts, policy.tools.count {it.value==ToolRule.Block}, policy.tools.count {it.value==ToolRule.Ask})){go(reviewOverridesPage)}
            SettingsLink("history",prefLabel(reviewLogPage),if(entries.isEmpty())uiString(R.string.pref_no_records) else
                uiString(R.string.pref_review_history_counts, entries.size, entries.count {it.outcome==ReviewOutcome.Blocked})){go(reviewLogPage)}
        }
        SettingsSection(uiString(R.string.pref_argument_restrictions)){
            SettingsSwitch(uiString(R.string.pref_block_sensitive_files),policy.blockCredentials,summary=
                uiString(R.string.pref_protect_env_signing_keys_and_local)){save(policy.copy(blockCredentials=it))}
            SettingsAction(uiString(R.string.pref_blocked_path_fragments),termsSummary(policy.blockedPaths,uiString(R.string.pref_restrict_specific_files_or_folders))){editing="path"}
            SettingsAction(uiString(R.string.pref_blocked_command_fragments),termsSummary(policy.blockedCommands,uiString(R.string.pref_check_commands_and_python_code))){editing="command"}
            if(policy.blockCredentials || policy.blockedPaths.isNotEmpty())
                SettingsInfo(uiString(R.string.pref_multi_file_actions_restricted),uiString(R.string.pref_cross_file_searches_project_diff_reviews))
        }
        SettingsSection(uiString(R.string.pref_applies_to)){
            SettingsInfo(uiString(R.string.pref_assistant_tools_in_all_projects),uiString(R.string.pref_assistant_permissions_apply_first_blocks_take),"lock")
            SettingsInfo(uiString(R.string.pref_phone_control),uiString(R.string.pref_shared_grants_expire_with_the_session))
        }
    }
    SettingsSection(uiString(R.string.pref_manage)){
        SettingsAction(uiString(R.string.pref_restore_defaults),uiString(R.string.pref_reset_rules_and_restrictions_keeping_history)){restore=true}
    }
    DialogWhen(restore){
        WorkspaceDialog({restore=false},uiString(R.string.pref_restore_default_rules),text={Text(uiString(R.string.pref_remove_custom_limits_and_restore_approval))},
            confirmButton={WorkbenchButton({save(ToolReviewPolicy());restore=false}){Text(uiString(R.string.pref_restore))}},
            dismissButton={WorkbenchButton({restore=false}){Text(uiString(R.string.pref_cancel))}})
    }
    DialogRequest(editing){kind->
        val path=kind=="path"
        ReviewTerms(path,if(path)policy.blockedPaths else policy.blockedCommands,{editing=null}){values->
            save(if(path)policy.copy(blockedPaths=values) else policy.copy(blockedCommands=values))
            editing=null
        }
    }
}

private fun termsSummary(items:List<String>,empty:String)=if(items.isEmpty())empty else uiString(R.string.pref_review_restriction_count, items.size)

@Composable private fun ReviewTerms(path:Boolean,initial:List<String>,close:()->Unit,save:(List<String>)->Unit){
    var input by remember {mutableStateOf(initial.joinToString("\n"))}
    val lines=remember(input){input.lineSequence().map {it.trim()}.filter {it.isNotBlank()}.distinctBy {it.lowercase()}.toList()}
    val valid=lines.size<=ToolReviewPolicy.limit && lines.all {term->term.length<=120 && term.none {it.isISOControl()}}
    WorkspaceDialog(close,if(path)uiString(R.string.pref_blocked_path_fragments) else uiString(R.string.pref_blocked_command_fragments),text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text(if(path)uiString(R.string.pref_one_per_line_e_g_private)
                else uiString(R.string.pref_one_per_line_e_g_git))
            AideInput(input,{input=it},hint=uiString(R.string.pref_one_per_line_leave_blank_to),maxLines=6)
            Text(if(valid)uiString(R.string.pref_review_restriction_limit, lines.size, ToolReviewPolicy.limit)
                else uiString(R.string.pref_up_to_32_entries_of_120),style=MaterialTheme.typography.bodySmall,
                color=if(valid)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        }
    },confirmButton={WorkbenchButton({save(lines)},enabled=valid){Text(uiString(R.string.pref_save))}},
        dismissButton={WorkbenchButton(close){Text(uiString(R.string.pref_cancel))}})
}

@Composable private fun ReviewOverrides(policy:ToolReviewPolicy,save:(ToolReviewPolicy)->Unit){
    var query by rememberSaveable {mutableStateOf("")}
    var expanded by rememberSaveable {mutableStateOf("")}
    SettingsSection(uiString(R.string.pref_rule_priority)){
        SettingsInfo(uiString(R.string.pref_tighten_permissions_only),uiString(R.string.pref_non_sensitive_reads_run_directly_sensitive))
        SettingsForm {AideInput(query,{query=it},hint=uiString(R.string.pref_search_by_name_or_tool_id),icon="search",clearable=true)}
    }
    val groups=remember(query){
        val key=query.trim()
        reviewTools.values.filter {it.id.contains(key,true) || chatLabel(it.title).contains(key,true) || chatLabel(it.group).contains(key,true)}.groupBy {it.group}
    }
    if(groups.isEmpty())SettingsSection(uiString(R.string.pref_search_results)){SettingsInfo(uiString(R.string.pref_no_matching_tools),uiString(R.string.pref_try_another_name))}
    for((group,items) in groups){
        val open=expanded==group || query.isNotBlank()
        SettingsCard {
            val changed=items.count {it.id in policy.tools}
            top.yukonga.miuix.kmp.basic.BasicComponent(title=chatLabel(group),summary=uiString(R.string.pref_review_customized_count, items.size, changed),
                onClick=if(query.isBlank()){{expanded=if(open)"" else group}} else null,
                endActions={if(query.isBlank())Glyph(if(open)"up" else "down",18)})
            PanelExpansion(open){
                Column {
                    for(tool in items)key(tool.id){
                        val selected=policy.tools[tool.id] ?: ToolRule.Default
                        SettingsChoice(chatLabel(tool.title),ToolRule.entries.map {it.label},selected.label,tool.id,optionLabel=::chatLabel){label->
                            val choice=ToolRule.entries.first {it.label==label}
                            val updated=if(choice==ToolRule.Default)policy.tools-tool.id else policy.tools+(tool.id to choice)
                            save(policy.copy(tools=updated))
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ReviewHistory(entries:List<ReviewEntry>,clear:()->Unit){
    var confirm by remember {mutableStateOf(false)}
    var filter by rememberSaveable {mutableStateOf("全部")}
    var limit by rememberSaveable {mutableIntStateOf(12)}
    val date=remember {DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.MEDIUM)}
    val filtered=entries.filter {filter=="全部" || it.outcome.label==filter}
    SettingsSection(uiString(R.string.pref_on_device_history)){
        SettingsChoice(uiString(R.string.pref_review_result),listOf("全部")+ReviewOutcome.entries.map {it.label},filter,
            uiString(R.string.pref_keep_the_last_60_reviews_with),optionLabel={if(it=="全部")prefLabel(it) else chatLabel(it)}){filter=it;limit=12}
        if(entries.isNotEmpty())SettingsAction(uiString(R.string.pref_clear_review_history)){confirm=true}
    }
    SettingsSection(uiString(R.string.pref_recent_calls)+filtered.size){
        if(filtered.isEmpty())SettingsInfo(uiString(R.string.pref_no_records),uiString(R.string.pref_matching_reviews_appear_here))
        for(entry in filtered.take(limit)){
            val tool=reviewTools[entry.id]?.title?.let(::chatLabel) ?: uiString(R.string.pref_unknown_tool)
            SettingsInfo(tool+" · "+chatLabel(entry.outcome.label),date.format(Date(entry.timestamp)),
                if(entry.outcome in setOf(ReviewOutcome.Auto,ReviewOutcome.Full,ReviewOutcome.Approved,ReviewOutcome.Allowed,ReviewOutcome.Conversation))"check" else "lock")
        }
        if(limit<filtered.size)SettingsAction(uiString(R.string.pref_show_more)){limit+=12}
    }
    DialogWhen(confirm){
        WorkspaceDialog({confirm=false},uiString(R.string.pref_clear_review_history_722),text={Text(uiString(R.string.pref_delete_local_review_history_and_keep))},
            confirmButton={WorkbenchButton({clear();confirm=false}){Text(uiString(R.string.pref_clear_724))}},
            dismissButton={WorkbenchButton({confirm=false}){Text(uiString(R.string.pref_cancel))}})
    }
}
