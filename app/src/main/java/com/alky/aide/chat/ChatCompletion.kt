package com.alky.aide

import android.content.res.Configuration
import androidx.compose.animation.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import kotlin.math.roundToInt
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal val LocalCompletions=compositionLocalOf<CompletionSession?> {null}

// One short-lived prediction per project, thread and model. Both composers use it.
internal class CompletionSession(private val predict:suspend (CompletionQuery)->String){
    private var turn by mutableStateOf<CompletedTurn?>(null)
    private var followUp by mutableStateOf(false)
    private var last:CompletionQuery?=null
    private var predicted=""
    private var rejected by mutableStateOf<CompletionQuery?>(null)

    fun reset(){
        rejected=null
        turn=null
        followUp=false
        last=null
        predicted=""
    }

    fun completed(request:String,reply:String){
        reset()
        if(request.isBlank() || reply.isBlank())return
        val summary=request.take(240)
        val result=reply.takeLast(640)
        if(!safeContext(summary) || !safeContext(result))return
        turn=CompletedTurn(summary,result)
        followUp=true
    }

    fun edited(){followUp=false}

    fun dismissInline(prefix:String){
        rejected=CompletionQuery(prefix,turn)
        last=null
        predicted=""
    }
    fun dismissFollowUp(){
        followUp=false
        if(last?.prefix==""){
            last=null
            predicted=""
        }
    }

    fun query(value:TextFieldValue,focused:Boolean):CompletionQuery?{
        if(!value.selection.collapsed || value.selection.end!=value.text.length || value.composition!=null)return null
        if(value.text.isEmpty())return if(followUp)CompletionQuery("",turn) else null
        return if(focused && canSuggest(value.text))CompletionQuery(value.text,turn).takeUnless {it==rejected} else null
    }

    fun cached(query:CompletionQuery):String?{
        if(last==query)return predicted.removePrefix(query.prefix)
        if(last?.turn==query.turn && predicted.startsWith(query.prefix) && query.prefix.isNotEmpty())
            return predicted.drop(query.prefix.length)
        return null
    }

    suspend fun suggest(query:CompletionQuery):String {
        cached(query)?.let {return it}
        delay(if(query.prefix.isEmpty())550L else 850L)
        cached(query)?.let {return it}
        val raw=try{predict(query)}catch(e:CancellationException){throw e}catch(_:Exception){""}
        currentCoroutineContext().ensureActive()
        val suffix=completionText(query.prefix,raw)
        last=query
        predicted=query.prefix+suffix
        return suffix
    }
}

@Composable private fun inlineSuggestion(session:CompletionSession?,value:TextFieldValue,focused:Boolean):String {
    if(session==null)return ""
    LaunchedEffect(session,value.text){if(value.text.isNotEmpty())session.edited()}
    val query=session.query(value,focused) ?: return ""
    var suffix by remember(session,query){mutableStateOf(session.cached(query).orEmpty())}
    LaunchedEffect(session,query){suffix=session.suggest(query)}
    return suffix
}

// The suffix exists only in the visual representation. Copy, speech, the IME
// and the submit action all keep the original draft until explicit acceptance.
internal class CompletionPreview(private val suffix:String,private val color:Color):VisualTransformation {
    override fun filter(text:AnnotatedString):TransformedText {
        val shown=buildAnnotatedString {
            append(text)
            withStyle(SpanStyle(color=color)){append(suffix)}
        }
        return TransformedText(shown,object:OffsetMapping{
            override fun originalToTransformed(offset:Int)=offset
            override fun transformedToOriginal(offset:Int)=offset.coerceAtMost(text.length)
        })
    }
}

// Reissue one dropped first-focus request on touch keyboards. Once the
// IME has ever appeared, a user dismissal must keep it closed. Floating
// keyboards can be visible without occupying the bottom inset.
@Composable private fun RecoverDraftIme(focused:Boolean,text:String){
    val view=LocalView.current
    val keyboard=LocalSoftwareKeyboardController.current ?: return
    val config=LocalConfiguration.current
    if(config.keyboard!=Configuration.KEYBOARD_NOKEYS &&
        config.hardKeyboardHidden==Configuration.HARDKEYBOARDHIDDEN_NO)return
    val density=LocalDensity.current
    val ime=WindowInsets.ime
    val bars=WindowInsets.navigationBars
    val current by rememberUpdatedState(text)
    var checked by remember(view){mutableStateOf(false)}
    LaunchedEffect(focused,view){
        if(!focused || checked)return@LaunchedEffect
        fun visible()=ime.getBottom(density)>bars.getBottom(density)
        val responded=withTimeoutOrNull(650){
            snapshotFlow {visible() || current!=text}.first {it}
        }
        checked=true
        if(responded==true || !view.isAttachedToWindow || !view.hasWindowFocus())return@LaunchedEffect
        val insets=androidx.core.view.ViewCompat.getRootWindowInsets(view) ?: return@LaunchedEffect
        if(!visible() && current==text && !insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()))
            keyboard.show()
    }
}

@Composable internal fun ChatDraftField(draft:SpeechDraft,label:String,hint:String,maxLines:Int,modifier:Modifier=Modifier,
    folded:Boolean=false,fill:PromptFill=remember {PromptFill()}){
    val session=LocalCompletions.current
    var focused by remember {mutableStateOf(false)}
    val value=draft.field
    val focus=remember {FocusRequester()}
    val keyboard=LocalSoftwareKeyboardController.current
    fun typeHere(){
        focus.requestFocus()
        keyboard?.show()
    }
    RecoverDraftIme(focused,value.text)
    val suffix=inlineSuggestion(session,value,focused)
    val colors=MaterialTheme.colorScheme
    val grey=if(colors.surface.luminance()>.5f)Color(0xff858b89) else Color(0xffa1a7a5)
    val inline=suffix.takeIf {value.text.isNotEmpty()}.orEmpty()
    // Animate the appearance of a prediction once. A changed prefix must
    // invalidate the old suggestion immediately, even while a fade is running.
    val prediction by androidx.compose.animation.core.animateFloatAsState(
        if(inline.isEmpty())0f else 1f,tween(if(inline.isEmpty())0 else 135),label="行内联想")
    val transformation=if(inline.isEmpty())VisualTransformation.None else remember(inline,grey,prediction){
        CompletionPreview(inline,grey.copy(alpha=prediction))
    }
    var layout by remember {mutableStateOf<TextLayoutResult?>(null)}
    val touch=LocalTouch.current
    val sweep=if(fill.request==null)Modifier else promptFillEffect(fill,value.text,layout,colors.primary,grey)
    val accept by rememberUpdatedState {
        if(suffix.isNotEmpty() && draft.field==value && fill.request==null){
            val next=(value.text+suffix).take(draft.limit)
            if(next.length>value.text.length){
                fill.start(next,from=value.text.length)
                touch?.play(TouchCue.SelectText)
                session?.edited()
                draft.change(TextFieldValue(next,TextRange(next.length)))
            }
        }
    }
    val interaction=if(suffix.isEmpty())Modifier else Modifier
        .semantics {customActions=listOf(CustomAccessibilityAction(uiString(R.string.chat_complete_code, suffix)){accept();true})}
        .onPreviewKeyEvent {event->
            if(event.type==KeyEventType.KeyDown && !event.isShiftPressed && !event.isCtrlPressed &&
                !event.isAltPressed && !event.isMetaPressed && (event.key==Key.Tab || event.key==Key.DirectionRight)){
                accept();true
            }else false
        }.pointerInput(value.text,suffix){
            awaitEachGesture {
                val down=awaitFirstDown(pass=PointerEventPass.Initial)
                val result=layout ?: return@awaitEachGesture
                val shown=result.layoutInput.text.text
                if(shown!=value.text+suffix)return@awaitEachGesture
                val offset=result.getOffsetForPosition(down.position)
                if(offset<value.text.length || offset>shown.length)return@awaitEachGesture
                val hit=(maxOf(value.text.length,offset-1)..minOf(offset,shown.lastIndex)).any {
                    result.getBoundingBox(it).contains(down.position)
                }
                if(hit){
                    down.consume()
                    waitForUpOrCancellation(PointerEventPass.Initial)?.let {
                        it.consume()
                        session?.dismissInline(value.text)
                        typeHere()
                    }
                }
            }
        }
    // Selection handles live in a separate popup, outside the field's alpha layer.
    val selection=if(folded || movingQueueDraft())TextSelectionColors(Color.Transparent,Color.Transparent)
        else LocalTextSelectionColors.current
    CompositionLocalProvider(LocalTextSelectionColors provides selection){
        BasicTextField(value,draft.change,modifier.queueDraftMotion().focusRequester(focus).onFocusChanged {focused=it.isFocused}
            .semantics {contentDescription=label}.then(interaction),
            maxLines=maxLines,textStyle=chatBody().copy(color=colors.onSurface),cursorBrush=SolidColor(colors.primary),
            visualTransformation=transformation,onTextLayout={layout=it},
            decorationBox={inner->Box(Modifier.sendField().then(sweep)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){inner()}
                    if(inline.isNotEmpty())FillDraftButton(true){accept()}
                }
                val empty=value.text.isEmpty()
                AnimatedVisibility(empty,enter=fadeIn(tween(145))+slideInVertically(tween(180)){it/6},
                    exit=if(fill.request!=null)ExitTransition.None else fadeOut(tween(70))+slideOutVertically(tween(85)){-it/3}){
                    val placeholder=remember {mutableStateOf(suffix)}
                    if(empty)SideEffect {placeholder.value=suffix}
                    AnimatedContent(if(empty)suffix else placeholder.value,
                        modifier=if(empty)Modifier.revealPlaceholder() else Modifier.clearAndSetSemantics {},transitionSpec={
                        (fadeIn(tween(155,65))+slideInVertically(tween(200)){it/5}) togetherWith
                            fadeOut(tween(105)) using SizeTransform(clip=false){_,_->tween(190)}
                    },label="后续联想"){suggestion->
                        if(suggestion.isEmpty())ChatSwap(hint){text->Text(text,style=chatBody(),color=colors.onSurfaceVariant,maxLines=1)}
                        else FollowUp(suggestion,grey,maxLines,empty && suggestion==suffix,{
                            accept()
                        }){
                            touch?.play(TouchCue.Open)
                            session?.dismissFollowUp()
                            typeHere()
                        }
                    }
                }
            }})
    }
}

@Composable private fun FillDraftButton(active:Boolean,accept:()->Unit){
    Box(Modifier.size(36.dp,28.dp).clickable(enabled=active,role=Role.Button,onClick=accept),
        contentAlignment=Alignment.Center){
        Glyph("fillDraft",18,uiString(R.string.chat_fill_suggestion),MaterialTheme.colorScheme.primary)
    }
}

// Put the insert button after the last line. Reserving a column beside
// every line makes wrapped words jump when the suggestion is accepted.
@Composable private fun FollowUp(text:String,grey:Color,maxLines:Int,active:Boolean,
    accept:()->Unit,type:()->Unit){
    val style=chatBody()
    val measure=rememberTextMeasurer(cacheSize=1)
    Layout(content={
        Text(text,Modifier.clickable(enabled=active,interactionSource=null,indication=null,onClickLabel=uiString(R.string.chat_clear_suggestion),onClick=type),
            style=style,color=grey,maxLines=maxLines,overflow=TextOverflow.Ellipsis)
        FillDraftButton(active,accept)
    }){items,limits->
        val loose=limits.copy(minWidth=0,minHeight=0)
        val insert=items[1].measure(loose)
        val natural=measure.measure(text,style=style,maxLines=maxLines,constraints=loose)
        val last=natural.lineCount-1
        val rtl=natural.getParagraphDirection(natural.getLineStart(last))==ResolvedTextDirection.Rtl
        val edge=if(rtl)natural.getLineLeft(last) else natural.getLineRight(last)
        val free=if(rtl)edge else limits.maxWidth-edge
        val reserve=natural.didOverflowHeight || free<insert.width
        val label=items[0].measure(if(reserve)loose.copy(maxWidth=(limits.maxWidth-insert.width).coerceAtLeast(0)) else loose)
        val x=when {
            reserve -> if(rtl)0 else label.width
            rtl -> edge.roundToInt()-insert.width
            else -> edge.roundToInt()
        }
        val height=maxOf(label.height,insert.height,limits.minHeight)
        val width=maxOf(label.width+(if(reserve)insert.width else 0),x+insert.width,limits.minWidth)
        layout(width.coerceAtMost(limits.maxWidth),height){
            label.place(if(reserve && rtl)insert.width else 0,(height-label.height)/2)
            insert.place(x,height-insert.height)
        }
    }
}
