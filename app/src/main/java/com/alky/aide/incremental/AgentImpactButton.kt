package com.alky.aide

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The global header has no project title. Reserve its space for a direct
 * route into the current conversation, including on compact phones. */
@Composable internal fun AgentImpactButton(journal:DeviceJournal,thread:String,liveTurn:String?,revision:Int,
    viewing:Boolean,toggle:()->Unit){
    val touch=LocalTouch.current
    val colors=MiuixTheme.colorScheme
    var count by remember(journal,thread,liveTurn){mutableIntStateOf(0)}
    LaunchedEffect(journal,thread,liveTurn,revision){
        count=try {
            withContext(Dispatchers.IO){
                journal.agentEvents(thread,liveTurn).asSequence().filterNot {it.undone}
                    .map {it.path}.distinct().count()
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){0} // the tracking page presents the storage error
    }
    val shade by animateColorAsState(colors.primary.copy(alpha=if(viewing).12f else 0f),panelSpring(),label="监控状态")
    WorkbenchButton({touch?.play(TouchCue.Detent);toggle()},Modifier.semantics {
        contentDescription="变更监控"
        selected=viewing
        stateDescription=(if(liveTurn!=null)"本轮" else "最近一次助手修改")+"，"+count+" 个文件"
    }){
        Row(Modifier.background(shade,CircleShape).padding(horizontal=6.dp,vertical=5.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
            Text("变更监控",style=chatBody(),color=colors.primary,maxLines=1,softWrap=false)
            ChatSlot(count.takeIf {it>0}){value->
                ChatSwap(value,align=Alignment.Center){
                    Text(if(it>99)"99+" else it.toString(),style=chatLabel(),color=colors.primary,
                        modifier=Modifier.background(colors.primary.copy(alpha=.12f),CircleShape).padding(horizontal=5.dp,vertical=1.dp))
                }
            }
        }
    }
}
