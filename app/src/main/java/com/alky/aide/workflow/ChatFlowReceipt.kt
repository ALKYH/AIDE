package com.alky.aide

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal class ChatFlowActions(
    val shelf:FlowShelf,val thread:String,val ready:Boolean,val compose:(()->Unit)?,
    val open:(String)->Unit,val start:(SavedFlow)->Unit
)

@Composable internal fun ChatFlowReceipt(id:String,actions:ChatFlowActions){
    val shelf=actions.shelf
    val raw by pref(shelf.store,"item.$id","")
    val receipt by pref(shelf.store,"report.$id","")
    val flow=remember(shelf,id,raw,receipt){shelf.get(id)}
    if(flow==null){
        Text(uiString(R.string.work_workflow_deleted),style=workspaceMeta())
        return
    }
    val live=FlowRuns.live?.takeIf {it.project==shelf.project && it.id==id}
    val bound=flow.thread==actions.thread
    val valid=remember(flow.spec){runCatching {FlowDsl.validate(flow.spec)}.isSuccess}
    val state=when{
        !bound -> uiString(R.string.work_linked_chat_changed)
        live!=null -> uiString(R.string.work_turn_detail, live.sent.coerceAtLeast(1), live.detail)
        !valid -> uiString(R.string.work_draft)
        else -> when(flow.report?.state){
            "success" -> uiString(R.string.work_done_messages, flow.report.sent)
            "failed" -> uiString(R.string.work_workflow_failed)
            "interrupted","stopped" -> uiString(R.string.work_stopped_state)
            else -> uiString(R.string.work_linked_to_this_chat)
        }
    }
    Row(Modifier.fillMaxWidth().padding(top=4.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Column(Modifier.weight(1f)){
            Text(flow.spec.name,style=workspaceBody(),maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(state,style=workspaceMeta(),maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        WorkbenchButton({actions.open(id)}){Text(uiString(R.string.work_view_workflow))}
        if(bound && valid)WorkbenchButton({
            if(live!=null)live.stop() else if(shelf.get(id)==flow)actions.start(flow)
        },enabled=live!=null || actions.ready,emphasis=WorkbenchEmphasis.Secondary){
            Text(if(live!=null)uiString(R.string.work_stop) else uiString(R.string.work_run))
        }
    }
}
