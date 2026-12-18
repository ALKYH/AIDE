package com.alky.aide

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults

private fun toolGlyph(name:String)=when(name){
    "list_files" -> "files"
    "read_file","read_lines" -> "file"
    "search_source" -> "search"
    "write_file","replace_at" -> "code"
    "git_status","git_diff" -> "graph"
    "install_apk","list_artifacts","inspect_release" -> "release"
    "run_project_tests","read_test_results" -> "check"
    "checkpoint_goal" -> "book"
    phoneTool -> "device"
    else -> "term"
}

private fun toolStateLabel(record:JSONObject,pending:Boolean)=when(record.optString("state")){
    "running"->if(pending)"待审批" else "执行中"
    "ok"->"已完成"
    "failed"->"失败"
    else->"已停止"
}

@Composable internal fun ToolActivityCard(id:String,timeline:ChatTimeline,record:JSONObject,pending:Boolean,
    open:()->Unit){
    val touch=LocalTouch.current
    val state=record.optString("state")
    val name=record.optString("name")
    val title=remember(name){reviewTool(name)?.title ?: name}
    val running=state=="running"
    val output=if(running)toolOutput(timeline,id,record) else record.optString("detail")
    val label=toolStateLabel(record,pending)
    val colors=MaterialTheme.colorScheme
    val accent=when(state){
        "running","ok"->colors.primary
        "failed"->colors.error
        else->colors.outline
    }
    val type=MaterialTheme.typography
    val headHeight=with(LocalDensity.current){maxOf(32.dp,type.labelLarge.lineHeight.toDp()+8.dp)}
    val logHeight=with(LocalDensity.current){type.bodySmall.lineHeight.toDp()*2+2.dp}
    // The same two lines belong to the tool from start to finish. The full log opens
    // separately, so completion and expansion cannot move an adjacent Markdown reply.
    Card(Modifier.fillMaxWidth().padding(vertical=4.dp),colors=CardDefaults.defaultColors(color=colors.surfaceContainerLow)){
        Row(Modifier.fillMaxWidth().height(headHeight).clickable(role=Role.Button,onClickLabel="查看工具详情"){
            touch?.play(TouchCue.Open)
            open()
        }.semantics {stateDescription=label}.padding(horizontal=12.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Glyph(toolGlyph(name),16,tint=accent)
            Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically){
                Text(title,style=type.labelLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(name!=title)Text(name,Modifier.padding(start=8.dp),style=type.labelSmall,
                    maxLines=1,overflow=TextOverflow.Ellipsis,color=colors.onSurfaceVariant)
            }
            Box(Modifier.size(6.dp).background(accent,CircleShape))
            Text(label,style=type.labelSmall,color=accent)
            Glyph("expand",15,tint=colors.onSurfaceVariant)
        }
        val preview=if(running)output.takeLast(1600) else record.optString("summary").ifBlank {output}
        if(running)FollowingLog(preview,Modifier.fillMaxWidth().height(logHeight).padding(horizontal=12.dp),padding=0.dp)
        else Box(Modifier.fillMaxWidth().height(logHeight).clickable(role=Role.Button,onClickLabel="查看原始输出"){
            open()
        }.padding(horizontal=12.dp)){
            Text(preview,maxLines=2,overflow=TextOverflow.Ellipsis,style=type.bodySmall,color=colors.onSurfaceVariant)
        }
        Spacer(Modifier.height(6.dp))
        if(running)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp),color=accent,trackColor=colors.surfaceVariant)
        else Spacer(Modifier.height(2.dp))
    }
}

// Host the dialog outside LazyColumn. A long streamed reply may recycle its source row.
@Composable internal fun ToolOutputDialog(id:String,timeline:ChatTimeline,pending:Boolean,close:()->Unit){
    val record=toolRecord(timeline,id)
    val name=record.optString("name")
    val running=record.optString("state")=="running"
    val label=toolStateLabel(record,pending)
    val output=toolOutput(timeline,id,record)
    val colors=MaterialTheme.colorScheme
    val accent=if(record.optString("state")=="failed")colors.error else colors.primary
    val type=MaterialTheme.typography
    WorkspaceDialog(close,name,text={
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(WorkbenchGap)){
            Text(label,color=accent,style=type.labelLarge)
            val args=record.optString("arguments")
            val content=if(!running && args.isNotBlank() && !output.startsWith(args))args+"\n\n"+output else output
            val height=LocalConfiguration.current.screenHeightDp.dp
            if(content.isNotBlank())FollowingLog(content,Modifier.fillMaxWidth().heightIn(max=height*.45f),followInitially=running)
            else SelectionContainer {Text("暂无输出",style=type.bodyMedium)}
        }
    },confirmButton={WorkbenchButton(close){Text("关闭")}})
}
