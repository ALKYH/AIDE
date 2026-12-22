package com.alky.aide

import androidx.compose.animation.*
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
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

    fun reset(){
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
        return if(focused && canSuggest(value.text))CompletionQuery(value.text,turn) else null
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

@Composable internal fun ChatDraftField(draft:SpeechDraft,label:String,hint:String,maxLines:Int,modifier:Modifier=Modifier,
    folded:Boolean=false){
    val session=LocalCompletions.current
    var focused by remember {mutableStateOf(false)}
    val value=draft.field
    val suffix=inlineSuggestion(session,value,focused)
    val colors=MaterialTheme.colorScheme
    val grey=if(colors.surface.luminance()>.5f)Color(0xff858b89) else Color(0xffa1a7a5)
    val inline=suffix.takeIf {value.text.isNotEmpty()}.orEmpty()
    val transformation=remember(inline,grey){
        if(inline.isEmpty())VisualTransformation.None else CompletionPreview(inline,grey)
    }
    var layout by remember {mutableStateOf<TextLayoutResult?>(null)}
    val touch=LocalTouch.current
    val accept by rememberUpdatedState {
        val next=value.text+suffix
        draft.change(TextFieldValue(next,TextRange(next.length)))
    }
    val interaction=if(suffix.isEmpty())Modifier else Modifier
        .semantics {customActions=listOf(CustomAccessibilityAction("补全：$suffix"){accept();true})}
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
                    waitForUpOrCancellation(PointerEventPass.Initial)?.let {it.consume();accept()}
                }
            }
        }
    // Selection handles live in a separate popup, outside the field's alpha layer.
    val selection=if(folded || movingQueueDraft())TextSelectionColors(Color.Transparent,Color.Transparent)
        else LocalTextSelectionColors.current
    CompositionLocalProvider(LocalTextSelectionColors provides selection){
        BasicTextField(value,draft.change,modifier.queueDraftMotion().onFocusChanged {focused=it.isFocused}
            .semantics {contentDescription=label}.then(interaction),
            maxLines=maxLines,textStyle=chatBody().copy(color=colors.onSurface),cursorBrush=SolidColor(colors.primary),
            visualTransformation=transformation,onTextLayout={layout=it},
            decorationBox={inner->Box{
                inner()
                if(value.text.isEmpty()){
                    AnimatedContent(suffix,transitionSpec={
                        (fadeIn(tween(155,65))+slideInVertically(tween(200)){it/5}) togetherWith
                            fadeOut(tween(105)) using SizeTransform(clip=false){_,_->tween(190)}
                    },label="后续联想"){suggestion->
                        if(suggestion.isEmpty())Text(hint,style=chatBody(),color=colors.onSurfaceVariant,maxLines=1)
                        else Row(verticalAlignment=Alignment.CenterVertically){
                            val active=suggestion==suffix
                            Text(suggestion,Modifier.weight(1f,fill=false).clickable(enabled=active){accept()},
                                style=chatBody(),color=grey,maxLines=maxLines,overflow=TextOverflow.Ellipsis)
                            Box(Modifier.size(32.dp,22.dp).clickable(enabled=active){
                                touch?.play(TouchCue.Close)
                                session?.dismissFollowUp()
                            },contentAlignment=Alignment.Center){Glyph("close",15,"清除本次联想",grey)}
                        }
                    }
                }
            }})
    }
}
