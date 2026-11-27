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
                    Text("调试沙箱",style=MaterialTheme.typography.titleSmall)
                    Box{
                        ActionIcon("settings","沙箱选项"){menu=true}
                        WorkbenchMenu(menu,{menu=false},listOf(
                            WorkbenchChoice("全屏打开应用",enabled=session.ready){runCatching {session.fullScreen()}.onFailure {notice=it.message.orEmpty()}},
                            WorkbenchChoice("重新构建沙箱",enabled=!building,activate=build),
                            WorkbenchChoice("安装调试包",activate=install)
                        ),alignEnd=true)
                    }
                    ActionIcon("close","关闭沙箱"){session.close()}
                }
                Text(if(building)"正在构建沙箱" else notice.ifBlank {session.status},Modifier.padding(end=12.dp,bottom=8.dp),
                    style=MaterialTheme.typography.bodySmall,maxLines=3)
                if(!building && !session.ready)Row {
                    if(session.needsInstall)WorkbenchButton(install){Text("安装调试包")}
                    if(session.status.startsWith("请先构建"))WorkbenchButton(build){Text("构建沙箱")}
                    else WorkbenchButton({notice="";session.connect()}){Text("重新连接")}
                }
            }
        }}
    }
}
