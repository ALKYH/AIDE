package com.alky.aide

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.IconButton

internal fun displayModelName(name:String):String =
    if(name==offlineModel)uiString(R.string.pref_local_assistant) else name

@Composable internal fun ChatModelPicker(model:String,models:List<String>,choose:(String)->Unit,
    busy:Boolean,manage:()->Unit){
    val controls=LocalChatControls.current
    val active=LocalPanelActive.current
    val dismissInput=rememberDismissChatInput()
    val touch=LocalTouch.current
    var open by remember(active,busy){mutableStateOf(false)}
    var openingSettings by remember(active,busy){mutableStateOf(false)}
    val levels=controls?.levels.orEmpty()
    val effort=controls?.effort.orEmpty()
    fun localizedEffort(level:String?)=if(level=="none")uiString(R.string.chat_off) else chatLabel(effortLabel(level))
    val label=uiString(R.string.chat_model_current, displayModelName(model))
    val state=if(levels.isEmpty())null else uiString(R.string.chat_effort_current, localizedEffort(effort))
    val colors=MaterialTheme.colorScheme
    IconHint(if(state==null)label else uiString(R.string.chat_detail_state, label, state),!busy){
        IconButton(onClick={
            dismissInput()
            touch?.play(TouchCue.Open)
            open=true
        },enabled=!busy,modifier=Modifier.semantics {
            contentDescription=label
            if(state!=null)stateDescription=state
        },minWidth=48.dp,minHeight=48.dp){
            ChatSwap(model to effort,align=Alignment.Center){(_,value)->
                Box(contentAlignment=Alignment.Center){
                    Glyph("model",22,tint=colors.onSurface.copy(alpha=if(busy).38f else 1f))
                    AnimatedVisibility(value.isNotEmpty(),modifier=Modifier.offset(x=9.dp,y=9.dp)){
                        Box(Modifier.size(15.dp).background(colors.surfaceContainerHigh,CircleShape),contentAlignment=Alignment.Center){
                            Glyph("effort",12,tint=colors.primary)
                        }
                    }
                }
            }
        }
    }
    ChatPickerSheet(open,uiString(R.string.chat_model_reasoning),{open=false},onDismissFinished={
        if(openingSettings){
            openingSettings=false
            if(active && !busy)manage()
        }
    }){
        // Keep the rows stationary when changing model inside the sheet.
        val first=remember {model}
        val names=remember(models,first){(listOf(first)+models).filter {it.isNotBlank()}.distinct()}
        ChatSlot(controls?.takeIf {levels.isNotEmpty()}){current->
            ChatPickerGroup(uiString(R.string.chat_effort)){
                key(model){
                    val values=remember(current.levels){(listOf("")+current.levels).distinct()}
                    val options=remember(values){values.map {RailOption(localizedEffort(it))}}
                    val narrow=LocalConfiguration.current.screenWidthDp-56 < values.size*43*LocalDensity.current.fontScale
                    fun apply(level:String){
                        if(!busy && open){
                            current.chooseEffort(level)
                            open=false
                        }
                    }
                    if(!narrow && options.all {it.label.length<=2}){
                        OptionRail(options,localizedEffort(effort),Modifier.padding(6.dp),enabled=!busy){name->
                            values.firstOrNull {localizedEffort(it)==name}?.let {apply(it)}
                        }
                    }else LazyColumn(Modifier.fillMaxWidth().heightIn(max=196.dp),
                        state=rememberLazyListState(values.indexOf(effort).coerceAtLeast(0))){
                        items(values,key={it}){level->
                            ChatPickerRow(localizedEffort(level),"effort",level==effort,!busy){apply(level)}
                        }
                    }
                }
            }
        }
        ChatPickerGroup(uiString(R.string.chat_model)){
            // A provider may advertise hundreds of models. Compose just the visible rows.
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=224.dp)){
                items(names,key={it}){name->
                    ChatPickerRow(displayModelName(name),if(name==offlineModel)"assistant" else "model",name==model,!busy){
                        if(!busy && open){
                            if(name==model)open=false else choose(name)
                        }
                    }
                }
            }
        }
        ChatActionRow("settings",uiString(R.string.chat_manage_model),opensPage=true){
            if(open && !busy){openingSettings=true;open=false}
        }
    }
}
