package com.alky.aide

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

// A recognition result is one edit. Interim hypotheses never enter the shared draft.
internal fun insertSpeech(value:TextFieldValue, result:String, limit:Int):TextFieldValue? {
    val spoken=result.trim()
    if(spoken.isEmpty())return null
    val start=value.selection.min
    val end=value.selection.max
    val prefix=value.text.take(start)
    val suffix=value.text.drop(end)
    fun word(c:Char?)=c!=null && c.code<128 && c.isLetterOrDigit()
    val before=if((prefix.startsWith("/") && prefix.none(Char::isWhitespace)) ||
        (word(prefix.lastOrNull()) && word(spoken.first())))" " else ""
    val after=if(word(spoken.last()) && word(suffix.firstOrNull()))" " else ""
    val insertion=before+spoken+after
    if(value.text.length-(end-start)+insertion.length>limit)return null
    return TextFieldValue(prefix+insertion+suffix,TextRange(start+insertion.length))
}

internal class SpeechDraft(val field:TextFieldValue,val limit:Int,val change:(TextFieldValue)->Unit)

@Composable internal fun rememberSpeechDraft(text:String,edit:(String)->Unit,limit:Int=Int.MAX_VALUE):SpeechDraft {
    // Keep IME composition and selection local. External edits (e.g. /device) put the caret at the end.
    var current by remember {mutableStateOf(TextFieldValue(text,TextRange(text.length)))}
    val field=if(current.text==text)current else TextFieldValue(text,TextRange(text.length))
    SideEffect {current=field}
    return SpeechDraft(field,limit){next->
        val accepted=if(next.text.length<=limit)next else next.copy(text=next.text.take(limit))
        current=accepted
        if(accepted.text!=text)edit(accepted.text)
    }
}

@Composable internal fun SpeechInput(text:String,edit:(String)->Unit,modifier:Modifier=Modifier,
    label:String?=null,hint:String?=null,maxLines:Int=3,limit:Int=Int.MAX_VALUE,active:Boolean=true,owner:Any?=null) {
    val draft=rememberSpeechDraft(text,edit,limit)
    val description=label ?: hint.orEmpty()
    top.yukonga.miuix.kmp.basic.TextField(draft.field,draft.change,
        modifier.semantics {contentDescription=description},
        label=description,useLabelAsPlaceholder=label==null,
        trailingIcon={if(active)SpeechButton(draft,owner)},
        singleLine=maxLines==1,maxLines=maxLines)
}
