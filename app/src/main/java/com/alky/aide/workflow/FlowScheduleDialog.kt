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

private val frequencies=linkedMapOf("off" to "手动","daily" to "每天","weekdays" to "周一至五","interval" to "间隔")
private val intervals=linkedMapOf("15" to "15 分","30" to "30 分","60" to "1 小时","180" to "3 小时")

@Composable internal fun FlowScheduleDialog(initial:FlowSchedule,onDismiss:()->Unit,onSave:(FlowSchedule)->Unit){
    var mode by rememberSaveable(initial){mutableStateOf(initial.kind)}
    var hour by rememberSaveable(initial){mutableIntStateOf(initial.hour)}
    var minute by rememberSaveable(initial){mutableIntStateOf(initial.minute)}
    var interval by rememberSaveable(initial){mutableStateOf(initial.interval.toString())}
    val minutes=interval.toIntOrNull()?.takeIf {it in 15..1440}
    val valid=mode!="interval" || minutes!=null
    val choice=FlowSchedule(mode,hour,minute,minutes ?: initial.interval)

    WorkspaceDialog(onDismiss,"定时运行",text={
        val colors=MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            OptionRail(frequencies.values.map {RailOption(it)},frequencies.getValue(mode)){
                mode=frequencies.entries.first { option->option.value==it }.key
            }
            PanelSwap(when(mode){"off" -> 0; "interval" -> 2; else -> 1}){section->
                when(section){
                    0 -> Text("只在点按运行时启动。",color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
                    1 -> Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        TimeColumn("小时",hour,23){hour=it}
                        Text(":",style=MaterialTheme.typography.titleLarge,color=colors.primary)
                        TimeColumn("分钟",minute,59){minute=it}
                    }
                    else -> Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                        AideInput(interval,{ if(it.length<=4 && it.all {c->c in '0'..'9'}) interval=it },
                            label="间隔分钟数",keyboardType=KeyboardType.Number)
                        OptionRail(intervals.values.map {RailOption(it)},intervals[interval].orEmpty()){
                            interval=intervals.entries.first {option->option.value==it}.key
                        }
                    }
                }
            }
            PanelExpansion(mode!="off"){
                Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                    val detail=when {
                        !valid -> "请输入 15 至 1440 分钟"
                        mode=="interval" -> choice.label()+"运行一次"
                        mode=="off" -> ""
                        else -> remember(choice){
                            val whenDue=Instant.ofEpochMilli(choice.nextTime(System.currentTimeMillis())).atZone(ZoneId.systemDefault())
                            "下次计划  "+whenDue.format(DateTimeFormatter.ofPattern("M 月 d 日  HH:mm",Locale.CHINA))
                        }
                    }
                    Text(detail,style=MaterialTheme.typography.labelLarge,color=if(valid)colors.primary else colors.error)
                    Text("后台沿用模型和工具审批规则，需要确认时请从通知返回对话。完全访问仅在原会话有效。按设备本地时间运行，系统省电时可能延后。",
                        style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                }
            }
        }
    },confirmButton={WorkbenchButton({onSave(choice)},enabled=valid){Text("保存")}},
        dismissButton={WorkbenchButton(onDismiss){Text("取消")}})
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
