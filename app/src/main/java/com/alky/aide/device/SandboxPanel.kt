package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun SandboxPanel(session:SandboxSession,building:Boolean,build:()->Unit,install:()->Unit){
    var menu by remember(session.open){mutableStateOf(false)}
    var notice by remember {mutableStateOf("")}
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp)){
        androidx.compose.animation.AnimatedVisibility(session.open,Modifier.align(Alignment.TopEnd),
            enter=androidx.compose.animation.slideInHorizontally(panelSpring()){it/2}+androidx.compose.animation.fadeIn(panelSpring()),
            exit=androidx.compose.animation.slideOutHorizontally(panelDismiss()){it/2}+androidx.compose.animation.fadeOut(panelDismiss())){
        FloatingPanel(Modifier.widthIn(max=280.dp)){
            Column(Modifier.padding(start=12.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(uiString(R.string.extra_sandboxpanel_debug),style=MaterialTheme.typography.titleSmall)
                    Box{
                        ActionIcon("settings",uiString(R.string.extra_sandboxpanel_options)){menu=true}
                        WorkbenchMenu(menu,{menu=false},listOf(
                            WorkbenchChoice(uiString(R.string.extra_sandboxpanel_full),enabled=session.ready){runCatching {session.fullScreen()}.onFailure {notice=it.message.orEmpty()}},
                            WorkbenchChoice(uiString(R.string.extra_sandboxpanel_rebuild),enabled=!building,activate=build),
                            WorkbenchChoice(uiString(R.string.extra_sandboxpanel_install),activate=install)
                        ),alignEnd=true)
                    }
                    ActionIcon("close",uiString(R.string.extra_sandboxpanel_close)){session.close()}
                }
                Text(if(building)uiString(R.string.extra_sandboxpanel_building) else notice.ifBlank {session.status},Modifier.padding(end=12.dp,bottom=8.dp),
                    style=MaterialTheme.typography.bodySmall,maxLines=3)
                if(!building && !session.ready)Row {
                    if(session.needsInstall)WorkbenchButton(install){Text(uiString(R.string.extra_sandboxpanel_install))}
                    if(session.status.startsWith(uiString(R.string.extra_sandboxpanel_required)))WorkbenchButton(build){Text(uiString(R.string.extra_sandboxpanel_build))}
                    else WorkbenchButton({notice="";session.connect()}){Text(uiString(R.string.extra_sandboxpanel_connect))}
                }
            }
        }}
    }
}
