package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.NumberPicker

private val frequencies=linkedMapOf("daily" to "每天","weekdays" to "工作日","weekly" to "每周","interval" to "间隔","cron" to "Cron")
private val intervals=linkedMapOf("15" to "15 分","30" to "30 分","60" to "1 小时","180" to "3 小时")

@Composable private fun ruleChoice(title:String,options:Map<String,String>,active:String,change:(String)->Unit){
    SettingsChoice(title,options.values.toList(),options[active] ?: options.values.first()){
        value->change(options.entries.first {it.value==value}.key)
    }
}

private fun conversationTitles(shelf:FlowShelf,selected:String):Map<String,String> {
    val active=shelf.chat.getString("chatThread","first") ?: "first"
    val entries=shelf.chat.all
    val keys=entries.keys.filter {it.startsWith("thread.")}.map {it.removePrefix("thread.")}
        .sortedByDescending {entries["seen.$it"] as? Long ?: 0L}
    return (listOf(selected,active)+keys).distinct().mapIndexed {index,id->
        val key=if(id==active)"chat" else "thread.$id"
        val name=entries["workflow.name.$id"] as? String ?: (entries[key] as? String)?.lineSequence()
            ?.firstOrNull {it.startsWith("你 · ")}?.removePrefix("你 · ")?.take(28) ?: uiString(R.string.work_new_chat)
        id to (if(id==active)uiString(R.string.work_current_prefix)+name else (index+1).toString()+" · "+name)
    }.toMap()
}

@Composable internal fun FlowScheduleDialog(flow:SavedFlow,shelf:FlowShelf,onDismiss:()->Unit,onSave:(FlowSchedule)->Unit){
    val projectFiles=shelf.chat.getString("projectType","") !in setOf(deviceType,"apk")
    val currentFile=shelf.chat.getString("lastFile","").orEmpty()
    val initial=flow.schedule
    val context=androidx.compose.ui.platform.LocalContext.current
    var mode by rememberSaveable(initial){mutableStateOf(initial.kind)}
    var hour by rememberSaveable(initial){mutableIntStateOf(initial.hour)}
    var minute by rememberSaveable(initial){mutableIntStateOf(initial.minute)}
    var weekday by rememberSaveable(initial){mutableStateOf(initial.event.takeIf {it in weeklyTriggers} ?: "1")}
    var interval by rememberSaveable(initial){mutableStateOf(initial.interval.toString())}
    var file by rememberSaveable(initial){mutableStateOf(initial.watch)}
    var fsEvent by rememberSaveable(initial){mutableStateOf(initial.event.takeIf {it in fileTriggers} ?: "changed")}
    var share by rememberSaveable(initial){mutableStateOf(initial.event.takeIf {it in shareTriggers} ?: "files")}
    var git by rememberSaveable(initial){mutableStateOf(initial.event.takeIf {it in gitTriggers} ?: "commit")}
    var device by rememberSaveable(initial){mutableStateOf(initial.event.takeIf {it in deviceTriggers} ?: "charge")}
    var chat by rememberSaveable(initial){mutableStateOf(initial.event.takeIf {it in chatTriggers} ?: "success")}
    var thread by rememberSaveable(initial){mutableStateOf(initial.source.takeIf {initial.kind=="chat"} ?: flow.thread)}
    var hook by rememberSaveable(initial){mutableStateOf(initial.event.takeIf {it in hookTriggers} ?: "intent")}
    var cron by rememberSaveable(initial){mutableStateOf(initial.source.takeIf {initial.kind=="cron"} ?: "0 9 * * 1-5")}
    var bluetooth by remember {mutableStateOf(bluetoothAllowed(context))}
    val needsBluetooth=mode=="device" && device in setOf("bluetooth","disconnect") && !bluetooth
    val requestBluetooth=androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()){bluetooth=it}
    val result=remember(mode,hour,minute,weekday,interval,file,fsEvent,share,git,device,chat,thread,hook,cron,projectFiles){
        runCatching {
            if(WorkflowTriggerRegistry[mode].projectOnly)require(projectFiles){uiString(R.string.work_switch_to_a_project)}
            when(mode){
                "daily","weekdays" -> FlowSchedule(mode,hour,minute)
                "weekly" -> FlowSchedule(mode,hour,minute,event=weekday)
                "cron" -> FlowSchedule(mode,source=cron.trim())
                "interval" -> FlowSchedule(mode,interval=interval.toIntOrNull() ?: 0)
                "file","directory" -> FlowSchedule(mode,interval=15,watch=file.trim(),event=fsEvent)
                "share" -> FlowSchedule(mode,event=share)
                "git" -> FlowSchedule(mode,event=git,interval=15)
                "device" -> FlowSchedule(mode,event=device,interval=15)
                "chat" -> FlowSchedule(mode,event=chat,source=thread)
                "hook" -> FlowSchedule(mode,event=hook)
                else -> FlowSchedule()
            }
        }
    }
    val choice=result.getOrNull()
    val valid=choice!=null && !needsBluetooth
    val group=WorkflowTriggerRegistry[mode].group
    val categories=remember(projectFiles){WorkflowTriggerRegistry.groups(projectFiles)}
    WorkspaceDialog(onDismiss,uiString(R.string.work_trigger_type),text={
        val colors=MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(9.dp)){
            categories.forEach {row->
                OptionRail(row.map {RailOption(workLabel(it.group))},workLabel(group)){label->
                    if(label!=workLabel(group))mode=row.first {workLabel(it.group)==label}.kind
                }
            }
            if(group=="定时")OptionRail(frequencies.values.map {RailOption(workLabel(it))},workLabel(frequencies.getValue(mode))){
                mode=frequencies.entries.first {option->workLabel(option.value)==it}.key
            }
            PanelSwap(mode){section->
                Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    when(section){
                        "off" -> Text(uiString(R.string.work_runs_only_when_you_tap_run),style=workspaceBody())
                        "share" -> {
                            ruleChoice(uiString(R.string.work_shared_content_type),shareTriggers.mapValues {workLabel(it.value)},share){share=it}
                            Text(uiString(R.string.work_choose_whether_to_run_when_sharing),style=workspaceBody())
                        }
                        "file","directory" -> {
                            OptionRail(listOf(RailOption(uiString(R.string.work_file)),RailOption(uiString(R.string.work_folder))),
                                if(section=="file")uiString(R.string.work_file) else uiString(R.string.work_folder)){
                                mode=if(it==uiString(R.string.work_file))"file" else "directory"
                            }
                            ruleChoice(uiString(R.string.work_watch_for),fileTriggers.mapValues {workLabel(it.value)},fsEvent){fsEvent=it}
                            AideInput(file,{file=it.take(192)},label=if(section=="file")uiString(R.string.work_file_path_e_g_data_orders) else uiString(R.string.work_folder_path_e_g_data))
                            val path=if(section=="file")currentFile else currentFile.substringBeforeLast('/',"")
                            if(validWatch(path) && path!=file)SettingsAction(if(section=="file")uiString(R.string.work_use_current_file) else uiString(R.string.work_use_current_folder),path){file=path}
                            Text(uiString(R.string.work_checks_about_every_15_min_without),style=workspaceBody())
                        }
                        "cron" -> {
                            AideInput(cron,{cron=it.take(120)},label=uiString(R.string.work_min_hr_day_month_weekday))
                            Text(uiString(R.string.work_0_9_1_5_runs_at),style=workspaceBody())
                        }
                        "git" -> {
                            ruleChoice(uiString(R.string.work_git_event),gitTriggers.mapValues {workLabel(it.value)},git){git=it}
                            Text(uiString(R.string.work_checks_locally_about_every_15_min),style=workspaceBody())
                        }
                        "chat" -> {
                            val threads by produceState<Map<String,String>>(emptyMap(),shelf,initial){
                                val selected=thread
                                value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                                    conversationTitles(shelf,selected)
                                }
                            }
                            if(threads.isNotEmpty())ruleChoice(uiString(R.string.work_watch_chat),threads,thread){thread=it}
                            else Text(uiString(R.string.work_loading_chats),style=workspaceBody())
                            ruleChoice(uiString(R.string.work_event),chatTriggers.mapValues {workLabel(it.value)},chat){chat=it}
                            Text(uiString(R.string.work_only_user_chats_trigger_runs_workflow),style=workspaceBody())
                        }
                        "device" -> {
                            ruleChoice(uiString(R.string.work_device_event),deviceTriggers.mapValues {workLabel(it.value)},device){device=it}
                            if(needsBluetooth)SettingsAction(uiString(R.string.work_allow_nearby_devices),uiString(R.string.work_needed_for_bluetooth_events)){
                                if(android.os.Build.VERSION.SDK_INT>=31)requestBluetooth.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
                            }
                            Text(when(device){
                                "bluetooth","disconnect" -> uiString(R.string.work_only_connection_events_are_used_device)
                                "wifi","network" -> uiString(R.string.work_checks_the_default_network_on_changes)
                                else -> uiString(R.string.work_checks_charging_on_changes_or_about)
                            },style=workspaceBody())
                        }
                        "hook" -> {
                            ruleChoice(uiString(R.string.work_method),hookTriggers.mapValues {workLabel(it.value)},hook){hook=it}
                            if(initial.kind=="hook" && hook==initial.event)FlowHookPanel(shelf,flow)
                            else Text(uiString(R.string.work_save_and_reopen_for_an_example),style=workspaceBody())
                        }
                        "daily","weekdays","weekly" -> {
                            if(section=="weekly")ruleChoice(uiString(R.string.work_weekday),weeklyTriggers.mapValues {workLabel(it.value)},weekday){weekday=it}
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),
                                verticalAlignment=Alignment.CenterVertically) {
                                TimeColumn(uiString(R.string.work_hour),hour,23){hour=it}
                                Text(":",style=MaterialTheme.typography.titleLarge,color=colors.primary)
                                TimeColumn(uiString(R.string.work_minute),minute,59){minute=it}
                            }
                        }
                        "interval" -> {
                            AideInput(interval,{if(it.length<=4 && it.all {c->c in '0'..'9'})interval=it},
                                label=uiString(R.string.work_interval_minutes),keyboardType=KeyboardType.Number)
                            OptionRail(intervals.values.map {RailOption(workLabel(it))},workLabel(intervals[interval].orEmpty())){
                                interval=intervals.entries.first {option->workLabel(option.value)==it}.key
                            }
                        }
                    }
                }
            }
            PanelExpansion(mode!="off" && mode!="share"){
                Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                    val detail=when {
                        needsBluetooth -> uiString(R.string.work_allow_bluetooth_connections_first)
                        choice==null -> workScheduleError(workError(result.exceptionOrNull()?.localizedMessage.orEmpty()))
                        choice.watch.isNotBlank() -> uiString(R.string.work_watching)+choice.watch
                        choice.kind=="interval" -> choice.displayLabel()
                        choice.calendar -> remember(choice){
                            val whenDue=Instant.ofEpochMilli(choice.nextTime(System.currentTimeMillis())).atZone(ZoneId.systemDefault())
                            uiString(R.string.work_next_run)+whenDue.format(DateTimeFormatter.ofPattern(uiString(R.string.work_mmm_d_hh_mm),AppLanguages.current().configuration.locales[0]))
                        }
                        else -> choice.displayLabel()
                    }
                    Text(detail,style=MaterialTheme.typography.labelLarge,color=if(valid)colors.primary else colors.error)
                    Text(uiString(R.string.work_uses_current_model_and_approval_rules),
                        style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                }
            }
        }
    },confirmButton={WorkbenchButton({choice?.let(onSave)},enabled=valid){Text(uiString(R.string.work_save))}},
        dismissButton={WorkbenchButton(onDismiss){Text(uiString(R.string.work_cancel))}})
}

@Composable private fun RowScope.TimeColumn(title:String,value:Int,last:Int,change:(Int)->Unit){
    NumberPicker(value,change,modifier=Modifier.weight(1f).semantics {
        contentDescription=title
        stateDescription=value.toString()
        progressBarRangeInfo=ProgressBarRangeInfo(value.toFloat(),0f..last.toFloat(),last-1)
        setProgress { change(it.roundToInt().coerceIn(0,last));true }
    },range=0..last,visibleItemCount=3,wrapAround=true,label={it.toString().padStart(2,'0')},
        itemHeight=46.dp,textStyle=MaterialTheme.typography.titleLarge)
}
