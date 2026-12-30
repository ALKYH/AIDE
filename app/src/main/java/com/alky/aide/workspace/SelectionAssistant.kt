package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
            notice=uiString(R.string.work_code_or_access_changed_select_the)
        }
    }
    fun generate(request:SelectionSession){
        if(request.running || busy || !active)return
        if(model==null){configure=true;return}
        val change=request.action!=SelectionAction.Explain
        if(!readable || (change && !writable) || !currentPermission(change)){
            request.error=uiString(R.string.work_rules_block_this_action_on_the)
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
                    check(dirty || disk==request.target.source){uiString(R.string.work_file_changed_externally_reopen_it)}
                    request.baseline=disk
                }
                ensureActive()
                check(currentText==request.target.source && currentPermission(change)){uiString(R.string.work_selection_or_access_changed)}
                val answer=client().use {engine->
                    engine.respondToSelection(request.target,request.action,request.instruction){partial->
                        launch(Dispatchers.Main.immediate){
                            if(session===request && request.running)request.reply=partial
                        }
                    }
                }
                ensureActive()
                if(session!==request || currentText!=request.target.source)return@launch
                check(currentPermission(change)){uiString(R.string.work_access_changed_select_again)}
                request.reply=answer.explanation.orEmpty()
                val proposal=answer.review
                if(proposal!=null && proposal.pending.isEmpty()){
                    session=null
                    notice=uiString(R.string.work_no_changes_needed)
                }else request.review=proposal
            }catch(_:TimeoutCancellationException){
                request.error=uiString(R.string.work_model_timed_out_try_again)
            }catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){
                request.error=when(val message=e.localizedMessage?.let(::workError)){
                    "模型服务 HTTP 401","模型服务 HTTP 403"->uiString(R.string.work_check_the_api_key_and_model)
                    else->message?.take(180) ?: uiString(R.string.work_request_failed_try_again)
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
        catch(e:IllegalArgumentException){notice=workError(e.message.orEmpty());return}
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
                    check(session===request && canApply && currentPermission(true)){uiString(R.string.work_assistant_busy_or_access_changed_edit)}
                    check((disk==request.baseline || disk==before.expected) && currentText==before.expected &&
                        apply(before.expected,after.expected)){uiString(R.string.work_file_changed_reopen_it_to_avoid)}
                    request.baseline=disk
                    viewport.selection=TextRange(after.start,after.end)
                }
                touch?.play(if(choice==HunkChoice.Reject)TouchCue.Off else TouchCue.On)
                if(after.pending.isEmpty()){
                    session=null
                    notice=if(after.accepted==0)uiString(R.string.work_original_kept) else uiString(R.string.work_accepted_undo_available, after.accepted)
                }else request.review=after
            }catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){request.error=e.localizedMessage?.let(::workError)?.take(180) ?: uiString(R.string.work_could_not_apply_edit)}
            finally{request.running=false}
        }
    }
    rememberBackPreview(active && state!=null && !configure){finish()}
    if(review!=null){
        SelectionReviewPane(path,state.action,review,font,state.running || busy,state.error,::decide,::finish)
    }else editor {
        PanelExpansion((readable && selected!=null) || state!=null || notice.isNotBlank()){
            WorkspaceSurface(Modifier.padding(top=WorkbenchGap)){
                when {
                    state!=null->SelectionPanel(state,busy,run={generate(state)},close=::finish,settings={configure=true},follow={
                        followUp(state.target,state.reply)
                        finish()
                    })
                    notice.isNotBlank()->Row(Modifier.padding(start=14.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(notice,Modifier.weight(1f),style=workspaceBody())
                        ActionIcon("close",uiString(R.string.work_dismiss_tip)){notice=""}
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
                                Text(workSelection(action),maxLines=1,style=workspaceBody())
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
            ActionIcon("close",uiString(R.string.work_cancel_edit),onClick=close)
            AideInput(session.instruction,{session.instruction=it.take(2000)},Modifier.weight(1f).focusRequester(focus),
                hint=uiString(R.string.work_how_should_the_selection_change),maxLines=3)
            WorkbenchIcon("send",uiString(R.string.work_generate_edit),session.instruction.isNotBlank() && !busy,true,run)
        }
        return
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(start=12.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
            Glyph("skill",17,tint=colors.primary)
            Spacer(Modifier.width(6.dp))
            Text(if(session.running)uiString(R.string.work_selection, workSelection(session.action)) else uiString(R.string.work_selection_action, workSelection(session.action)),
                Modifier.weight(1f),style=workspaceBody(),color=colors.primary,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(session.running)ActionIcon("stop",uiString(R.string.work_stop_generation),onClick=close)
            else {
                if(session.error.isNotEmpty()){
                    if(session.action==SelectionAction.Edit)WorkbenchButton({session.error=""}){Text(uiString(R.string.work_edit_request))}
                    ActionIcon("model",uiString(R.string.work_selection_model),onClick=settings)
                    WorkbenchButton(run,enabled=!busy){Text(uiString(R.string.work_retry))}
                }else if(explain)WorkbenchButton(follow,enabled=!busy){Text(uiString(R.string.work_follow_up))}
                ActionIcon("close",uiString(R.string.work_close_selection_assistant),onClick=close)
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
