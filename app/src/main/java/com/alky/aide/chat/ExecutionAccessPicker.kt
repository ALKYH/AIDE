package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun ExecutionAccessPicker(settingsPage:Boolean=false){
    val gate=LocalReviewGate.current ?: return
    val settings=gate.settings
    val context=LocalContext.current
    val rules by pref(settings,ToolReviewPolicy.key,"")
    val policy=remember(rules){ToolReviewPolicy.decode(rules)}
    val device by pref(settings,"deviceMode",DeviceMode.STANDARD.name)
    val root=device==DeviceMode.ROOT.name
    val busy=LocalTimeline.current?.busy==true || gate.pending!=null
    val enabled=(!busy || gate.access==ExecutionAccess.Full) && !policy.invalid && policy.mode==ReviewMode.Standard
    val mode=gate.access
    var warning by remember(gate,rules,device,enabled){mutableStateOf(false)}
    val grants=LocalConversationGrants.current
    fun choose(next:ExecutionAccess){
        if(!enabled || next==mode || (busy && next!=ExecutionAccess.Restricted))return
        if(next==ExecutionAccess.Full)warning=true
        else {grants?.clear();gate.select(next)}
    }
    val summary=when {
        busy && mode==ExecutionAccess.Full->"可切回限制访问，已启动的命令需单独停止"
        busy->"请在当前任务结束后切换"
        !enabled->"当前规则集优先，请先切回「敏感操作审批」"
        gate.rootVerified->"免审批 · 已验证 Root 目录浏览权限"
        else->mode.summary
    }
    if(settingsPage){
        SettingsChoice("权限模式",ExecutionAccess.entries.map {it.label},mode.label,summary,enabled){label->
            choose(ExecutionAccess.entries.first {it.label==label})
        }
    }else Box {
        var menu by remember {mutableStateOf(false)}
        ChatSwap(mode,align=androidx.compose.ui.Alignment.Center){shown->
            val icon=when(shown){
                ExecutionAccess.Restricted->"lock"
                ExecutionAccess.Auto->"check"
                ExecutionAccess.Full->"warning"
            }
            Box {
                ActionIcon(icon,"执行权限，当前"+shown.label,enabled){menu=true}
                if(shown==ExecutionAccess.Full)Box(Modifier.align(androidx.compose.ui.Alignment.TopEnd)
                    .padding(4.dp).size(7.dp).background(MaterialTheme.colorScheme.error,androidx.compose.foundation.shape.CircleShape))
            }
        }
        WorkbenchMenu(menu,{menu=false},ExecutionAccess.entries.map {item->
            WorkbenchChoice(item.label,enabled=!busy || item==ExecutionAccess.Restricted,selected=mode==item){choose(item)}
        })
    }
    DialogWhen(warning){
        val scope=rememberCoroutineScope()
        var checking by remember {mutableStateOf(false)}
        var error by remember {mutableStateOf("")}
        var includeRoot by remember {mutableStateOf(root)}
        fun cancel(){warning=false}
        WorkspaceDialog(::cancel,"开启完全访问？",text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("当前对话和本项目终端将跳过工具审批，包括设为「每次询问」的工具。",color=MaterialTheme.colorScheme.error)
                Text("助手可能覆盖文件、执行脚本、联网、安装应用或将数据发给模型。仅在信任项目和模型时开启。明确禁止的规则与系统授权仍然有效。")
                SettingsSwitch("Root 目录访问",includeRoot,!checking,
                    summary="验证 UID 0 后，助手可以列出系统目录并将条目名称发送给模型。Bash 仍以应用身份运行。"){includeRoot=it;error=""}
                if(!includeRoot)Text("仅使用现有应用权限。需要访问根目录时请在这里打开开关。",style=MaterialTheme.typography.bodySmall)
                Text("切换对话、项目、模型或重启后退出完全访问。",style=MaterialTheme.typography.bodySmall)
                if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={
            WorkbenchButton({
                checking=true
                scope.launch {
                    try {
                        if(includeRoot)DeviceAccess.verifyRoot(context)
                        if(warning && enabled && gate.pending==null){
                            grants?.clear()
                            gate.select(ExecutionAccess.Full,includeRoot)
                            warning=false
                        }
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){error=e.localizedMessage ?: "授权失败"}
                    finally{checking=false}
                }
            },enabled=!checking && enabled){Text(if(checking)"正在验证…" else "确认开启")}
        },dismissButton={WorkbenchButton(::cancel){Text("取消")}})
    }
}
