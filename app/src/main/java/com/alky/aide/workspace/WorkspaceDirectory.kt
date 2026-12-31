package com.alky.aide

import androidx.compose.animation.core.animate
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun WorkspaceDirectoryButton(mode:String,expand:()->Unit,show:()->Unit,
    browser:(@Composable (Modifier,()->Unit)->Unit)?=null) {
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    fun open(){focus.clearFocus();keyboard?.hide();show()}
    val threshold=with(LocalDensity.current){28.dp.toPx()}
    var pull by remember {mutableFloatStateOf(0f)}
    val files=mode!="Git"
    val pullGesture=Modifier.draggable(
        state=rememberDraggableState {delta->pull=(pull+delta).coerceAtLeast(0f)},
        orientation=Orientation.Vertical,onDragStarted={pull=0f},onDragStopped={if(pull>=threshold*4){focus.clearFocus();keyboard?.hide();expand()} else if(pull>=threshold)open()}
    )
    if(browser!=null)browser(pullGesture,::open) else Box(pullGesture){
        ActionIcon(if(files)"files" else "graph",uiString(R.string.work_workspace_browser),onClick=::open)
    }
}

@Composable internal fun WorkspaceDirectorySheet(ws:Workspace,directory:String,current:String,mode:String,revision:Int,
    visible:MutableState<Boolean>,reveal:MutableFloatState,project:ProjectTreeState,selectMode:(String)->Unit,browse:(String)->Unit,expand:()->Unit,showDiff:(GitChange)->Unit,open:(String)->Unit,create:()->Unit,
    monitoring:Boolean=false,deviceContent:(@Composable (Boolean)->Unit)?=null) {
    val listMotion=LocalWorkspaceListMotion.current
    val files=mode!="Git"
    val backdrop=remember {mutableFloatStateOf(0f)}
    val threshold=with(LocalDensity.current){28.dp.toPx()}
    val keyboard=LocalSoftwareKeyboardController.current
    RetainedWorkspacePanel(visible.value,Modifier.padding(top=WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()+ProjectBarHeight).graphicsLayer {clip=true}){
        val showing=visible.value
        val focusManager=LocalFocusManager.current
        var ownsFocus by remember {mutableStateOf(false)}
        LaunchedEffect(showing,files,ws,revision,project.refresh){
            if(deviceContent==null && showing)project.loadGit(ws,revision,!files)
        }
        val tree=project.git
        val gitError=project.gitError
        val previewPage by rememberUpdatedState(mode)
        val currentTree by rememberUpdatedState(tree)
        var query by rememberSaveable {mutableStateOf("")}
        var searching by rememberSaveable {mutableStateOf(false)}
        val searchFocus=remember {FocusRequester()}
        val scope=rememberCoroutineScope()
        var motion by remember {mutableStateOf<Job?>(null)}
        var extra by remember {mutableFloatStateOf(0f)}
        var handingOff by remember {mutableStateOf(false)}
        fun settle(open:Boolean){
            motion?.cancel()
            handingOff=false
            motion=scope.launch {
                if(extra!=0f || listMotion?.active==true)launch {
                    val initial=extra
                    val initialProgress=reveal.floatValue
                    animate(1f,0f,animationSpec=panelSpring()){v,_->
                        extra=initial*v.coerceIn(0f,1f)
                        if(listMotion?.active==true)reveal.floatValue=initialProgress*v.coerceIn(0f,1f)
                    }
                    listMotion?.finish();reveal.floatValue=1f
                }
                animate(backdrop.floatValue,if(open)1f else 0f,animationSpec=if(open)panelSpring() else panelDismiss()){
                    value,_->backdrop.floatValue=value
                }
                if(!open)visible.value=false
            }
        }
        LaunchedEffect(showing){
            if(showing)settle(true) else {
                motion?.cancel()
                if(ownsFocus)focusManager.clearFocus(force=true)
                backdrop.floatValue=0f;extra=0f;handingOff=false;reveal.floatValue=1f;listMotion?.finish()
                query="";searching=false
            }
        }
        DisposableEffect(backdrop){onDispose {backdrop.floatValue=0f;reveal.floatValue=1f;listMotion?.finish()}}
        val close={if(!handingOff){keyboard?.hide();settle(false)}}
        val dismiss by rememberUpdatedState(close)
        DisposableEffect(showing,listMotion){
            if(showing)listMotion?.dismissSheet={dismiss()}
            onDispose {listMotion?.dismissSheet=null}
        }
        fun stopSearch(){query="";searching=false;keyboard?.hide()}
        val backProgress=rememberBackPreview(showing){if(searching)stopSearch() else close()}
        val focus=remember {FocusRequester()}
        LaunchedEffect(showing){if(showing && !searching)focus.requestFocus()}
        BoxWithConstraints(Modifier.fillMaxSize()
            .onFocusChanged {ownsFocus=it.hasFocus}
            .focusProperties {onExit={if(visible.value)cancelFocusChange()}}.focusGroup()){
            val ime=WindowInsets.ime.asPaddingValues().calculateBottomPadding()
            val height=minOf((maxHeight-ime).coerceAtLeast(0.dp),if(maxHeight<480.dp)minOf(340.dp,maxHeight*.84f) else maxHeight*.52f)
            val heightPx=with(LocalDensity.current){height.toPx().coerceAtLeast(1f)}
            val density=LocalDensity.current
            val remaining=with(density){(maxHeight-ime-height).toPx().coerceAtLeast(0f)}
            fun enter(){
                if(handingOff)return
                motion?.cancel();handingOff=true;keyboard?.hide()
                val startProgress=if(listMotion?.active==true)reveal.floatValue else 0f
                if(listMotion?.active!=true)listMotion?.start(previewPage,currentTree,project.rows)
                val start=extra
                reveal.floatValue=startProgress
                expand()
                motion=scope.launch {
                    animate(0f,1f,animationSpec=panelSpring()){v,_->
                        val progress=v.coerceIn(0f,1f)
                        extra=start+(remaining-start)*progress
                        reveal.floatValue=startProgress+(1f-startProgress)*progress
                    }
                    reveal.floatValue=1f
                    visible.value=false;listMotion?.finish()
                }
            }
            fun drag(delta:Float){
                if(handingOff)return
                val position=(backdrop.floatValue*heightPx+extra+delta).coerceIn(0f,heightPx+remaining)
                backdrop.floatValue=(position/heightPx).coerceAtMost(1f)
                extra=(position-heightPx).coerceAtLeast(0f)
                if(remaining>0f && (extra>0f || listMotion?.active==true)){
                    if(listMotion?.active!=true)listMotion?.start(previewPage,currentTree,project.rows)
                    reveal.floatValue=(extra/remaining).coerceIn(0f,1f)
                }
            }
            fun release(velocity:Float){
                if(handingOff)return
                if(extra>=threshold*1.7f || (extra>threshold*.4f && velocity>600f))enter()
                else settle(backdrop.floatValue>1f-threshold/heightPx && velocity >= -600f)
            }
            val dragArea=Modifier.draggable(rememberDraggableState {delta->drag(delta)},Orientation.Vertical,
                onDragStarted={if(!handingOff)motion?.cancel()},onDragStopped={release(it)})
            val handlePull by rememberUpdatedState<(Float)->Unit> {delta->drag(delta)}
            val finishPull by rememberUpdatedState<(Float)->Unit> {speed->release(speed)}
            val scrollPull=remember {
                object:NestedScrollConnection{
                    override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset{
                        if(source!=NestedScrollSource.UserInput || extra<=0f || available.y>=0f)return Offset.Zero
                        val consumed=available.y.coerceAtLeast(-extra)
                        handlePull(consumed);return Offset(0f,consumed)
                    }
                    override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
                        if(source!=NestedScrollSource.UserInput || available.y<=0f)return Offset.Zero
                        handlePull(available.y);return Offset(0f,available.y)
                    }
                    override suspend fun onPreFling(available:Velocity):Velocity{
                        if(extra<=0f && listMotion?.active!=true)return Velocity.Zero
                        finishPull(available.y);return Velocity(0f,available.y)
                    }
                }
            }
            val compact=height<240.dp
            fun handoffAlpha()=if(handingOff || listMotion?.active==true)((1f-reveal.floatValue)/.78f).coerceIn(0f,1f) else 1f
            val veil=MaterialTheme.colorScheme.scrim
            Box(Modifier.fillMaxSize().graphicsLayer {compositingStrategy=androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha; alpha=handoffAlpha()*backdrop.floatValue*(1f-kotlin.math.abs(backProgress.floatValue))}.background(veil.copy(alpha=.32f))
                .clickable(interactionSource=remember { MutableInteractionSource() },indication=null,onClick=close)
                .semantics {contentDescription=uiString(R.string.work_close_browser)})
            val settled by remember(backdrop,backProgress){derivedStateOf {extra==0f && backdrop.floatValue==1f && backProgress.floatValue==0f}}
            // Read drag distance during measure and draw. The list retains its half-sheet
            // viewport throughout the hand-off, so no row is added or clipped mid-flight.
            FloatingPanel(Modifier.widthIn(max=top.yukonga.miuix.kmp.layout.BottomSheetDefaults.maxWidth)
                .fillMaxWidth().layout {measurable,constraints->
                    val h=(height.roundToPx()+extra.roundToInt()).coerceIn(constraints.minHeight,constraints.maxHeight)
                    val panel=measurable.measure(constraints.copy(minHeight=h,maxHeight=h))
                    layout(panel.width,h){panel.place(0,0)}
                }.align(Alignment.TopCenter).graphicsLayer {
                    val slide=(backdrop.floatValue*(1f-kotlin.math.abs(backProgress.floatValue))).coerceIn(0f,1f)
                    alpha=handoffAlpha()
                    translationY=-(1f-slide)*heightPx
                    transformOrigin=androidx.compose.ui.graphics.TransformOrigin(.5f,0f)
                    scaleX=.995f+.005f*slide
                }
                .semantics {paneTitle=if(files)uiString(R.string.work_project_tree) else uiString(R.string.work_working_tree_changes)},settled=settled,cacheContent=false,topAnchored=true,
                shape=RoundedCornerShape(bottomStart=top.yukonga.miuix.kmp.layout.BottomSheetDefaults.cornerRadius,
                    bottomEnd=top.yukonga.miuix.kmp.layout.BottomSheetDefaults.cornerRadius)) {
                Column(Modifier.focusRequester(focus).focusable().fillMaxSize()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))){
                    val headingExit=Modifier.graphicsLayer {
                        if(handingOff || listMotion?.active==true){
                            val p=(reveal.floatValue/.45f).coerceIn(0f,1f)
                            alpha=1f-p;translationY=-12.dp.toPx()*p
                        }
                    }
                    Box(dragArea.then(headingExit)){
                        val detail=if(deviceContent!=null)null else if(files)directory.ifEmpty {uiString(R.string.work_project_root)} else tree?.let {it.branch+" · "+uiString(R.string.work_file_count, it.changes.size)}
                        val title=if(deviceContent!=null){if(files)uiString(R.string.work_device_files) else if(monitoring)uiString(R.string.work_change_monitor) else uiString(R.string.work_project_changes)}else if(files)uiString(R.string.work_project_tree) else uiString(R.string.work_working_tree_changes)
                        WorkspacePanelHeader(title,detail.takeUnless {compact}){
                            if(deviceContent==null && files){
                                ActionIcon(if(searching)"back" else "search",if(searching)uiString(R.string.work_end_search) else uiString(R.string.work_search_project_files)){
                                    if(searching)stopSearch() else searching=true
                                }
                                ActionIcon("plus",uiString(R.string.work_new_file)){close();create()}
                            }else if(deviceContent==null)ActionIcon("refresh",uiString(R.string.work_refresh_changes)){project.changed(null,null)}
                            ActionIcon("expand",if(files)uiString(R.string.work_open_files_page) else uiString(R.string.work_open_git_page)){enter()}
                        }
                    }
                    PanelSwap(searching,Modifier.fillMaxWidth().then(headingExit).padding(horizontal=WorkbenchGutter)){showSearch->
                        if(showSearch){
                            AideInput(query,{query=it},Modifier.fillMaxWidth().focusRequester(searchFocus),
                                hint=uiString(R.string.work_search_project_files),icon="search",clearable=true)
                            LaunchedEffect(Unit){searchFocus.requestFocus();keyboard?.show()}
                        }else top.yukonga.miuix.kmp.basic.TabRowWithContour(listOf(uiString(R.string.work_files_tab),if(deviceContent!=null)uiString(R.string.work_changes) else "Git"),if(files)0 else 1,
                            colors=workspaceTabs(),onTabSelected={selectMode(if(it==0)"文件" else "Git")},
                            modifier=Modifier.fillMaxWidth(),height=42.dp)
                    }
                    PanelSwap(files,Modifier.fillMaxWidth().weight(1f).nestedScroll(scrollPull),fixedSize=true,direction={_,to->if(to)-1 else 1}){filePreview->
                        if(deviceContent!=null){
                            if(showing)deviceContent(!filePreview)
                        }else if(!filePreview){
                            GitChangesPreview(tree?.changes,gitError){change->showDiff(change);close()}
                        }else{
                            ProjectTreeList(ws,project,current,directory,revision,showing && files,true,query,
                                browse=browse,open={entry->open(entry);close()},
                                contextRows=((height.value-145f)/40f).toInt().minus(1).coerceIn(0,8))
                        }
                    }
                    if(listMotion?.active==true)Spacer(Modifier.layout {_,constraints->
                        layout(0,extra.roundToInt().coerceAtMost(constraints.maxHeight)){}
                    })
                    PanelHandle(uiString(R.string.work_collapse_browser),dragArea,close)

                }
            }
        }
    }
}
