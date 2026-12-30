package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable internal fun AideInput(value:String,change:(String)->Unit,modifier:Modifier=Modifier,
    label:String?=null,hint:String?=null,icon:String?=null,clearable:Boolean=false,maxLines:Int=1,enabled:Boolean=true,
    keyboardType:KeyboardType=KeyboardType.Text){
    val display=LocalDisplay.current
    val palette=MaterialTheme.colorScheme
    val events=remember {MutableInteractionSource()}
    val focused by events.collectIsFocusedAsState()
    val shape=if(display.style==VisualStyle.CLASSIC)MaterialTheme.shapes.small else RoundedCornerShape(16.dp)
    val name:(@Composable ()->Unit)?=if(label!=null){{Text(label)}} else null
    val placeholder:(@Composable ()->Unit)?=if(hint!=null){{Text(hint)}} else null
    val leading:(@Composable ()->Unit)?=if(icon!=null){{
        // Miuix gives the icon its intrinsic width. Keep the hint clear of the icon.
        Box(Modifier.width(44.dp),contentAlignment=androidx.compose.ui.Alignment.Center){
            Glyph(icon,19,tint=palette.onSurfaceVariant)
        }
    }} else null
    val clear:(@Composable ()->Unit)?=if(enabled && clearable && value.isNotEmpty()){{ActionIcon("close",uiString(R.string.pref_clear_input)){change("")}}} else null
    val fieldModifier=modifier.fillMaxWidth().then(if(label==null && hint!=null)Modifier.semantics {contentDescription=hint} else Modifier)
    val keyboard=KeyboardOptions(keyboardType=keyboardType)
    if(LocalSettingsUi.current){
        top.yukonga.miuix.kmp.basic.TextField(value,change,fieldModifier,label=label ?: hint.orEmpty(),
            useLabelAsPlaceholder=label==null,leadingIcon=leading,trailingIcon=clear,enabled=enabled,
            singleLine=maxLines==1,maxLines=maxLines,keyboardOptions=keyboard)
        return
    }
    if(display.style!=VisualStyle.GLASS){
        OutlinedTextField(value,change,fieldModifier,label=name,placeholder=placeholder,leadingIcon=leading,trailingIcon=clear,
            enabled=enabled,singleLine=maxLines==1,maxLines=maxLines,keyboardOptions=keyboard,shape=shape,interactionSource=events)
        return
    }
    val light=palette.surface.luminance()>.5f
    val fill=Brush.verticalGradient(listOf(
        lerp(palette.surface,if(light)Color.White else palette.primaryContainer,.20f).copy(alpha=.94f),
        palette.surfaceContainer.copy(alpha=.82f)))
    val rim=if(focused)palette.primary else palette.outline.copy(alpha=if(light).34f else .54f)
    TextField(value,change,fieldModifier.background(fill,shape).border(if(focused)2.dp else 1.dp,rim,shape),
        enabled=enabled,label=name,placeholder=placeholder,leadingIcon=leading,trailingIcon=clear,shape=shape,
        singleLine=maxLines==1,maxLines=maxLines,keyboardOptions=keyboard,interactionSource=events,
        colors=TextFieldDefaults.colors(unfocusedContainerColor=Color.Transparent,focusedContainerColor=Color.Transparent,
            disabledContainerColor=Color.Transparent,focusedIndicatorColor=Color.Transparent,
            unfocusedIndicatorColor=Color.Transparent,disabledIndicatorColor=Color.Transparent))
}
