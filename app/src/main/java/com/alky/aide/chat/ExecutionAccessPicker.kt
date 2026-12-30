package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.*
import top.yukonga.miuix.kmp.basic.IconButton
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

private val AgentMode.icon:String get()=when(this){
    AgentMode.EXECUTE->"play"
    AgentMode.PLAN->"book"
    AgentMode.GOAL->"skill"
}

private val ExecutionAccess.icon:String get()=when(this){
    ExecutionAccess.Restricted->"lock"
    ExecutionAccess.Auto->"check"
    ExecutionAccess.Full->"warning"
}

private val executionModes get()=AgentMode.entries.map {RailOption(chatLabel(it.title),it.icon)}

@Composable internal fun ExecutionModePicker(mode:AgentMode,chooseMode:(AgentMode)->Unit,busy:Boolean){
    val gate=LocalReviewGate.current
    val access=gate?.access
    val touch=LocalTouch.current
    val dismissInput=rememberDismissChatInput()
    val active=LocalPanelActive.current
    var open by remember(gate,active){mutableStateOf(false)}
    val colors=MaterialTheme.colorScheme
    val label=uiString(R.string.chat_mode_current, chatLabel(mode.title))
    val state=access?.let {uiString(R.string.chat_access_current, chatLabel(it.label))}
    IconHint(if(state==null)label else uiString(R.string.chat_detail_state, label, state),true){
        IconButton(onClick={
            touch?.play(TouchCue.Open)
            dismissInput()
            open=true
        },modifier=Modifier.semantics {
            contentDescription=label
            if(state!=null)stateDescription=state
        },minWidth=48.dp,minHeight=48.dp){
            Box(contentAlignment=Alignment.Center){
                ChatSwap(mode,align=Alignment.Center){shown->Glyph(shown.icon,22,tint=colors.onSurface)}
                if(access!=null)ChatSwap(access,Modifier.offset(x=9.dp,y=9.dp),Alignment.Center){shown->
                    val full=shown==ExecutionAccess.Full
                    Box(Modifier.size(15.dp).background(if(full)colors.error else colors.surfaceContainerHigh,CircleShape),
                        contentAlignment=Alignment.Center){
                        Glyph(shown.icon,12,tint=if(full)colors.onError else colors.primary)
                    }
                }
            }
        }
    }
    ChatPickerSheet(open,uiString(R.string.chat_settings_run),{open=false}){
        val locked=busy || LocalTimeline.current?.busy==true || gate?.pending!=null
        ChatPickerGroup(uiString(R.string.chat_mode)){
            OptionRail(executionModes,chatLabel(mode.title),Modifier.padding(6.dp),enabled=!locked){title->
                if(!locked && title!=chatLabel(mode.title))chooseMode(AgentMode.entries.first {chatLabel(it.title)==title})
            }
        }
        PanelExpansion(mode==AgentMode.GOAL && LocalChatControls.current?.goals!=null){
            Text(uiString(R.string.chat_goal_help),
                Modifier.fillMaxWidth().padding(horizontal=WorkbenchGutter),style=chatLabel(),
                color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if(gate!=null)ExecutionAccessPicker(controllerBusy=busy)
    }
}

@Composable internal fun ExecutionAccessPicker(settingsPage:Boolean=false,controllerBusy:Boolean=false){
    val gate=LocalReviewGate.current ?: return
    val settings=gate.settings
    val context=LocalContext.current
    val rules by pref(settings,ToolReviewPolicy.key,"")
    val policy=remember(rules){ToolReviewPolicy.decode(rules)}
    val device by pref(settings,"deviceMode",DeviceMode.STANDARD.name)
    val root=device==DeviceMode.ROOT.name
    val busy=controllerBusy || LocalTimeline.current?.busy==true || gate.pending!=null
    val enabled=(!busy || gate.access==ExecutionAccess.Full) && !policy.invalid && policy.mode==ReviewMode.Standard
    val mode=if(settingsPage)gate.defaultAccess else gate.access
    var warning by remember(gate,rules,device,enabled){mutableStateOf(false)}
    val grants=LocalConversationGrants.current
    fun choose(next:ExecutionAccess){
        if(!enabled || next==mode || (busy && next!=ExecutionAccess.Restricted))return
        if(next==ExecutionAccess.Full)warning=true
        else {grants?.clear();if(settingsPage)gate.setDefault(next) else gate.select(next)}
    }
    val summary=when {
        busy && mode==ExecutionAccess.Full->uiString(R.string.chat_running_full)
        busy->uiString(R.string.chat_running_busy)
        !enabled->uiString(R.string.chat_mode_disabled)
        !settingsPage && gate.rootVerified->uiString(R.string.chat_full_privileges)
        else->chatLabel(mode.summary)
    }
    if(settingsPage){
        val choices = ExecutionAccess.entries.filter { it != ExecutionAccess.Full }
        SettingsChoice(uiString(R.string.aide_default_access),choices.map {chatLabel(it.label)},chatLabel(mode.label),summary,enabled){label->
            choose(ExecutionAccess.entries.first {chatLabel(it.label)==label})
        }
        if(gate.access!=mode)SettingsAction(uiString(R.string.aide_reset_access),chatLabel(gate.access.label),!busy){
            grants?.clear()
            gate.restoreDefault()
        }
    }else {
        ChatPickerGroup(uiString(R.string.chat_access)){
            ExecutionAccess.entries.forEach {item->
                val info=when(item){
                    ExecutionAccess.Restricted->uiString(R.string.chat_review_write)
                    ExecutionAccess.Auto->uiString(R.string.chat_review_auto)
                    ExecutionAccess.Full->uiString(R.string.chat_review_full)
                }
                ChatPickerRow(chatLabel(item.label),if(item==ExecutionAccess.Auto)"search" else item.icon,
                    selected=mode==item,enabled=enabled && (!busy || item==ExecutionAccess.Restricted),
                    summary=info){choose(item)}
            }
        }
        if(!enabled || busy || gate.rootVerified)Text(summary,
            Modifier.fillMaxWidth().padding(horizontal=WorkbenchGutter),style=chatLabel(),
            color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    DialogWhen(warning){
        val scope=rememberCoroutineScope()
        var checking by remember {mutableStateOf(false)}
        var error by remember {mutableStateOf("")}
        var includeRoot by remember {mutableStateOf(root)}
        fun cancel(){warning=false}
        WorkspaceDialog(::cancel,uiString(R.string.chat_full_title),text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text(uiString(R.string.chat_full_note),color=MaterialTheme.colorScheme.error)
                Text(uiString(R.string.chat_full_risks))
                SettingsSwitch(uiString(R.string.chat_root_access),includeRoot,!checking,
                    summary=uiString(R.string.chat_root_verify_hint)){includeRoot=it;error=""}
                if(!includeRoot)Text(uiString(R.string.chat_root_off),style=MaterialTheme.typography.bodySmall)
                Text(uiString(R.string.chat_full_exit),style=MaterialTheme.typography.bodySmall)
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
                    catch(e:Exception){error=e.localizedMessage ?: uiString(R.string.chat_grant_error)}
                    finally{checking=false}
                }
            },enabled=!checking && enabled){Text(if(checking)uiString(R.string.chat_verifying) else uiString(R.string.chat_confirm_on))}
        },dismissButton={WorkbenchButton(::cancel){Text(uiString(R.string.chat_cancel))}})
    }
}
