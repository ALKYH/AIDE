package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

private class SelectionSession(val target:CodeSelection,val action:SelectionAction){
    var instruction by mutableStateOf("")
    var running by mutableStateOf(false)
    var reply by mutableStateOf("")
    var error by mutableStateOf("")
    var review by mutableStateOf<SelectionReview?>(null)
    var baseline:String?=null
    var job:Job?=null
}

@Composable internal fun ColumnScope.AssistedEditor(
    path:String,source:String,dirty:Boolean,viewport:EditorViewport,selected:IntRange?,font:Int,
    active:Boolean,busy:Boolean,readable:Boolean,writable:Boolean,model:String?,
    modelForm:@Composable ()->Unit,client:()->TurnEngine,
    permitted:(Boolean)->Boolean,readDisk:suspend ()->String,apply:(String,String)->Boolean,
    followUp:(CodeSelection,String)->Unit,
    editor:@Composable ColumnScope.(@Composable ()->Unit)->Unit
){
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    val toolbar=LocalTextToolbar.current
    val touch=LocalTouch.current
    val scope=rememberCoroutineScope()
    var session by remember(viewport){mutableStateOf<SelectionSession?>(null)}
    var configure by remember {mutableStateOf(false)}
    var notice by remember(viewport){mutableStateOf("")}
    val currentText by rememberUpdatedState(source)
    val currentPermission by rememberUpdatedState(permitted)
    val canApply by rememberUpdatedState(active && !busy && readable && writable)
    val state=session
    val review=state?.review
    fun blur(){
        focus.clearFocus(force=true)
        toolbar.hide()
        keyboard?.hide()
    }
    fun finish(){
        session?.job?.cancel()
        session=null
        notice=""
    }
    DisposableEffect(viewport){onDispose {session?.job?.cancel()}}
    LaunchedEffect(notice){if(notice.isNotEmpty()){delay(3200);notice=""}}
    LaunchedEffect(source,selected,readable,writable){
        val pending=session ?: return@LaunchedEffect
        if(!readable || (pending.action!=SelectionAction.Explain && !writable) ||
            (pending.review==null && selected!=(pending.target.from until pending.target.until)) ||
            source!=(pending.review?.expected ?: pending.target.source)){
            finish()
            notice="代码或权限已变化，请重新选择"
        }
    }
    fun generate(request:SelectionSession){
        if(request.running || busy || !active)return
        if(model==null){configure=true;return}
        val change=request.action!=SelectionAction.Explain
        if(!readable || (change && !writable) || !currentPermission(change)){
            request.error="当前规则不允许对这段代码执行此操作"
            return
        }
        blur()
        request.reply=""
        request.error=""
        request.running=true
        request.job=scope.launch {
            try {
                if(change){
                    val disk=readDisk()
                    check(dirty || disk==request.target.source){"文件已在外部更改，请重新打开"}
                    request.baseline=disk
                }
                ensureActive()
                check(currentText==request.target.source && currentPermission(change)){"选区或权限已变化"}
                val answer=client().use {engine->
                    engine.respondToSelection(request.target,request.action,request.instruction){partial->
                        launch(Dispatchers.Main.immediate){
                            if(session===request && request.running)request.reply=partial
                        }
                    }
                }
                ensureActive()
                if(session!==request || currentText!=request.target.source)return@launch
                check(currentPermission(change)){"权限已变化，请重新选择"}
                request.reply=answer.explanation.orEmpty()
                val proposal=answer.review
                if(proposal!=null && proposal.pending.isEmpty()){
                    session=null
                    notice="这段代码无需修改"
                }else request.review=proposal
            }catch(_:TimeoutCancellationException){
                request.error="模型响应超时，请重试"
            }catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){
                request.error=when(val message=e.localizedMessage){
                    "模型服务 HTTP 401","模型服务 HTTP 403"->"模型认证失败，请检查密钥和服务权限"
                    else->message?.take(180) ?: "请求失败，请重试"
                }
            }
            finally{request.running=false}
        }
    }
    fun begin(action:SelectionAction){
        val range=selected ?: return
        if(busy || !active)return
        if(model==null){blur();configure=true;return}
        val selection=try{CodeSelection(path,source,range.first,range.last+1)}
        catch(e:IllegalArgumentException){notice=e.message.orEmpty();return}
        blur()
        touch?.play(TouchCue.Open)
        notice=""
        val next=SelectionSession(selection,action)
        session=next
        if(action!=SelectionAction.Edit)generate(next)
    }
    fun decide(index:Int,choice:HunkChoice){
        val request=session ?: return
        val before=request.review ?: return
        if(request.running || index !in before.pending.indices || !active)return
        request.running=true
        request.job=scope.launch {
            try {
                val after=when(choice){
                    HunkChoice.Accept->before.decide(index,true)
                    HunkChoice.Reject->before.decide(index,false)
                    HunkChoice.AcceptRest->before.acceptRemaining()
                }
                if(choice!=HunkChoice.Reject){
                    val disk=readDisk()
                    ensureActive()
                    check(session===request && canApply && currentPermission(true)){"助手忙碌或权限已变化，未应用这段修改"}
                    check((disk==request.baseline || disk==before.expected) && currentText==before.expected &&
                        apply(before.expected,after.expected)){"文件已变化，未覆盖现有内容，请重新打开文件"}
                    request.baseline=disk
                    viewport.selection=TextRange(after.start,after.end)
                }
                touch?.play(if(choice==HunkChoice.Reject)TouchCue.Off else TouchCue.On)
                if(after.pending.isEmpty()){
                    session=null
                    notice=if(after.accepted==0)"已保留原文" else "已接受 ${after.accepted} 处，可撤销"
                }else request.review=after
            }catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){request.error=e.localizedMessage?.take(180) ?: "无法应用修改"}
            finally{request.running=false}
        }
    }
    rememberBackPreview(active && state!=null && !configure){finish()}
    if(review!=null){
        SelectionReviewPane(path,state.action,review,font,state.running || busy,state.error,::decide,::finish)
    }else editor {
        PanelExpansion((readable && selected!=null) || state!=null || notice.isNotBlank()){
            Surface(Modifier.fillMaxWidth().padding(top=6.dp),shape=RoundedCornerShape(18.dp),
                color=MaterialTheme.colorScheme.surfaceContainer){
                when {
                    state!=null->SelectionPanel(state,busy,run={generate(state)},close=::finish,settings={configure=true},follow={
                        followUp(state.target,state.reply)
                        finish()
                    })
                    notice.isNotBlank()->Row(Modifier.padding(start=14.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(notice,Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                        ActionIcon("close","关闭提示"){notice=""}
                    }
                    else->Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                        for(action in SelectionAction.entries){
                            if(action!=SelectionAction.Explain && !writable)continue
                            WorkbenchButton({begin(action)},Modifier.weight(1f),enabled=active && !busy){
                                Glyph(when(action){
                                    SelectionAction.Explain->"book"
                                    SelectionAction.Edit->"diff"
                                    SelectionAction.Refactor->"skill"
                                },17)
                                Spacer(Modifier.width(6.dp))
                                Text(action.label,maxLines=1)
                            }
                        }
                    }
                }
            }
        }
    }
    ModelSheet(configure,{configure=false},modelForm)
    LaunchedEffect(model){if(model!=null)configure=false}
}

@Composable private fun SelectionPanel(session:SelectionSession,busy:Boolean,run:()->Unit,close:()->Unit,settings:()->Unit,follow:()->Unit){
    val colors=MaterialTheme.colorScheme
    val explain=session.action==SelectionAction.Explain
    if(session.action==SelectionAction.Edit && !session.running && session.error.isEmpty()){
        val focus=remember { FocusRequester() }
        LaunchedEffect(focus){focus.requestFocus()}
        Row(Modifier.fillMaxWidth().padding(start=4.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically){
            ActionIcon("close","取消修改",onClick=close)
            AideInput(session.instruction,{session.instruction=it.take(2000)},Modifier.weight(1f).focusRequester(focus),
                hint="描述如何修改选区",maxLines=3)
            WorkbenchIcon("send","生成修改",session.instruction.isNotBlank() && !busy,true,run)
        }
        return
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(start=12.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
            Glyph("skill",17,tint=colors.primary)
            Spacer(Modifier.width(6.dp))
            Text(if(session.running)"正在"+session.action.label+"选区…" else "选区"+session.action.label,
                Modifier.weight(1f),style=MaterialTheme.typography.labelLarge,color=colors.primary,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(session.running)ActionIcon("stop","停止生成",onClick=close)
            else {
                if(session.error.isNotEmpty()){
                    if(session.action==SelectionAction.Edit)WorkbenchButton({session.error=""}){Text("改要求")}
                    ActionIcon("model","配置选区模型",onClick=settings)
                    WorkbenchButton(run,enabled=!busy){Text("重试")}
                }else if(explain)WorkbenchButton(follow,enabled=!busy){Text("继续追问")}
                ActionIcon("close","关闭选区助手",onClick=close)
            }
        }
        if(session.error.isNotEmpty())Text(session.error,Modifier.padding(start=14.dp,end=14.dp,bottom=12.dp),
            color=colors.error,style=MaterialTheme.typography.bodySmall,maxLines=4,overflow=TextOverflow.Ellipsis)
        else if(explain && session.reply.isNotBlank()){
            val scroll=rememberScrollState()
            Column(Modifier.fillMaxWidth().heightIn(max=186.dp).verticalScroll(scroll).padding(start=14.dp,end=14.dp,bottom=12.dp)){
                AssistantReply(session.reply,rememberChatMarkdown(),compact=true,streaming=session.running)
            }
        }
    }
}
