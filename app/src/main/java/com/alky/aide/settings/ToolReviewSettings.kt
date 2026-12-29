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
        if(next.mode!=ReviewMode.Standard || policy.invalid)gate?.select(ExecutionAccess.Restricted)
        raw=next.encode()
    }
    var restore by remember {mutableStateOf(false)}
    var editing by remember {mutableStateOf<String?>(null)}
    if(policy.invalid){
        SettingsSection("审查已暂停"){
            SettingsInfo("安全规则无法读取","已阻止工具执行。请恢复默认规则后重试。","lock")
        }
    }else if(page==reviewOverridesPage){
        ReviewOverrides(policy,::save)
        return
    }else{
        SettingsSection("执行权限"){
            ExecutionAccessPicker(settingsPage=true)
            var packages by pref(settings,"execution.packages","off")
            SettingsSwitch("管理外部 Termux 工具",packages=="on",summary="允许检查版本、安装缺少的开发工具。需要外部 Termux 和运行命令权限，安装会联网并可能更新依赖。"){packages=if(it)"on" else "off"}
            var terminal by pref(settings,"execution.terminal","off")
            SettingsSwitch("允许助手调用内置 Bash",terminal=="on",summary="默认关闭。命令可访问应用数据、读写文件和联网，输出会返回给模型。"){terminal=if(it)"on" else "off"}
        }
        LocalConversationGrants.current?.let {grants->
            val scopes=grants.scopes
            if(scopes.isNotEmpty())SettingsSection("本对话授权"){
                for(scope in scopes)key(scope){
                    SettingsAction("撤销 · "+scope.title,scope.summary){grants.revoke(scope)}
                }
                if(scopes.size>1)SettingsAction("撤销全部授权","仅对之后的请求生效"){grants.clear()}
            }
        }
        SettingsSection("工具调用"){
            SettingsChoice("规则集",ReviewMode.entries.map {it.label},policy.mode.label,policy.mode.help){choice->
                save(policy.copy(mode=ReviewMode.entries.first {it.label==choice}))
            }
            SettingsLink("settings",reviewOverridesPage,if(policy.tools.isEmpty())"全部跟随规则集" else
                "禁止 "+policy.tools.count {it.value==ToolRule.Block}+" 项 · 每次询问 "+
                    policy.tools.count {it.value==ToolRule.Ask}+" 项"){go(reviewOverridesPage)}
            SettingsLink("history",reviewLogPage,if(entries.isEmpty())"暂无记录" else
                "最近 "+entries.size+" 次 · 规则拦截 "+entries.count {it.outcome==ReviewOutcome.Blocked}+" 次"){go(reviewLogPage)}
        }
        SettingsSection("参数限制"){
            SettingsSwitch("禁止访问敏感文件",policy.blockCredentials,summary=
                "保护 .env、签名密钥和本机配置。关闭后按执行权限审批。"){save(policy.copy(blockCredentials=it))}
            SettingsAction("禁止的路径片段",termsSummary(policy.blockedPaths,"限制指定文件或目录")){editing="path"}
            SettingsAction("禁止的命令片段",termsSummary(policy.blockedCommands,"检查终端命令和 Python 代码")){editing="command"}
            if(policy.blockCredentials || policy.blockedPaths.isNotEmpty())
                SettingsInfo("多文件操作已受限","跨文件搜索、项目差异审查和一键创建运行 Kotlin 应用无法排除受保护路径，已一并阻止。")
        }
        SettingsSection("适用范围"){
            SettingsInfo("所有项目的助手工具","先检查助手权限，再应用审查规则。禁止优先，完全访问会跳过「每次询问」。路径限制只检查文件工具的路径参数，无法隔离命令或构建脚本。","lock")
            SettingsInfo("手机操作","共享授权仅适用于本次会话。沙箱操作的禁止规则同样限制对应的手机动作。要求每次询问的动作不能在悬浮窗自动执行。")
        }
    }
    SettingsSection("管理"){
        SettingsAction("恢复默认规则","重置规则集和所有限制，保留审查记录"){restore=true}
    }
    DialogWhen(restore){
        WorkspaceDialog({restore=false},"恢复默认规则？",text={Text("将移除自定义限制，恢复敏感操作审批。助手权限不变。")},
            confirmButton={WorkbenchButton({save(ToolReviewPolicy());restore=false}){Text("恢复默认")}},
            dismissButton={WorkbenchButton({restore=false}){Text("取消")}})
    }
    DialogRequest(editing){kind->
        val path=kind=="path"
        ReviewTerms(path,if(path)policy.blockedPaths else policy.blockedCommands,{editing=null}){values->
            save(if(path)policy.copy(blockedPaths=values) else policy.copy(blockedCommands=values))
            editing=null
        }
    }
}

private fun termsSummary(items:List<String>,empty:String)=if(items.isEmpty())empty else "已设置 "+items.size+" 条限制"

@Composable private fun ReviewTerms(path:Boolean,initial:List<String>,close:()->Unit,save:(List<String>)->Unit){
    var input by remember {mutableStateOf(initial.joinToString("\n"))}
    val lines=remember(input){input.lineSequence().map {it.trim()}.filter {it.isNotBlank()}.distinctBy {it.lowercase()}.toList()}
    val valid=lines.size<=ToolReviewPolicy.limit && lines.all {term->term.length<=120 && term.none {it.isISOControl()}}
    WorkspaceDialog(close,if(path)"禁止的路径片段" else "禁止的命令片段",text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text(if(path)"每行一个片段，例如 private/ 或 signing.properties。路径包含片段即拦截，不区分大小写。"
                else "每行一个片段，例如 git push。忽略大小写、引号和连续空白。片段匹配无法识别所有等效命令，完整限制请禁用对应工具。")
            AideInput(input,{input=it},hint="每行一条，留空清除",maxLines=6)
            Text(if(valid)"已填写 "+lines.size+" / "+ToolReviewPolicy.limit+" 条。请勿填写密码和密钥。"
                else "最多 32 条，每条至多 120 字，不支持控制字符。",style=MaterialTheme.typography.bodySmall,
                color=if(valid)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        }
    },confirmButton={WorkbenchButton({save(lines)},enabled=valid){Text("保存")}},
        dismissButton={WorkbenchButton(close){Text("取消")}})
}

@Composable private fun ReviewOverrides(policy:ToolReviewPolicy,save:(ToolReviewPolicy)->Unit){
    var query by rememberSaveable {mutableStateOf("")}
    var expanded by rememberSaveable {mutableStateOf("")}
    SettingsSection("规则优先级"){
        SettingsInfo("仅可收紧权限","非敏感读取默认免确认，敏感操作默认询问。禁止规则始终生效，切换规则集不会清除单项设置。")
        SettingsForm {AideInput(query,{query=it},hint="搜索名称或工具 ID",icon="search",clearable=true)}
    }
    val groups=remember(query){
        val key=query.trim()
        reviewTools.values.filter {it.title.contains(key,true) || it.id.contains(key,true) || it.group.contains(key,true)}.groupBy {it.group}
    }
    if(groups.isEmpty())SettingsSection("搜索结果"){SettingsInfo("没有匹配的工具","请尝试其他名称。")}
    for((group,items) in groups){
        val open=expanded==group || query.isNotBlank()
        SettingsCard {
            val changed=items.count {it.id in policy.tools}
            top.yukonga.miuix.kmp.basic.BasicComponent(title=group,summary=items.size.toString()+" 项 · 自定义 "+changed+" 项",
                onClick=if(query.isBlank()){{expanded=if(open)"" else group}} else null,
                endActions={if(query.isBlank())Glyph(if(open)"up" else "down",18)})
            PanelExpansion(open){
                Column {
                    for(tool in items)key(tool.id){
                        val selected=policy.tools[tool.id] ?: ToolRule.Default
                        SettingsChoice(tool.title,ToolRule.entries.map {it.label},selected.label,tool.id){label->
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
    SettingsSection("本机记录"){
        SettingsChoice("审查结果",listOf("全部")+ReviewOutcome.entries.map {it.label},filter,
            "最多保留 60 次审查，仅记录时间、工具和审批结果。批准不代表执行成功。"){filter=it;limit=12}
        if(entries.isNotEmpty())SettingsAction("清空审查记录"){confirm=true}
    }
    SettingsSection("最近调用 · "+filtered.size){
        if(filtered.isEmpty())SettingsInfo("暂无记录","符合筛选条件的审查记录会显示在这里。")
        for(entry in filtered.take(limit)){
            val tool=reviewTools[entry.id]?.title ?: "未知工具"
            SettingsInfo(tool+" · "+entry.outcome.label,date.format(Date(entry.timestamp)),
                if(entry.outcome in setOf(ReviewOutcome.Auto,ReviewOutcome.Full,ReviewOutcome.Approved,ReviewOutcome.Allowed,ReviewOutcome.Conversation))"check" else "lock")
        }
        if(limit<filtered.size)SettingsAction("查看更多"){limit+=12}
    }
    DialogWhen(confirm){
        WorkspaceDialog({confirm=false},"清空审查记录？",text={Text("本机的审查记录将被移除，已设置的规则会保留。")},
            confirmButton={WorkbenchButton({clear();confirm=false}){Text("清空")}},
            dismissButton={WorkbenchButton({confirm=false}){Text("取消")}})
    }
}
