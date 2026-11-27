package com.alky.aide

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal data class RailOption(val label:String,val icon:String?=null)

/** Taps and keyboard activation select immediately. A drag previews a choice until release. */
@Composable internal fun OptionRail(options:List<RailOption>,selected:String,modifier:Modifier=Modifier,
    iconOnly:Boolean=false,enabled:Boolean=true,select:(String)->Unit){
    if(options.isEmpty())return
    val colors=MaterialTheme.colorScheme
    val native=LocalSettingsUi.current
    val panel=top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
    val classic=!native && LocalDisplay.current.style==VisualStyle.CLASSIC
    val track=RoundedCornerShape(if(classic)6.dp else 18.dp)
    val thumb=RoundedCornerShape(if(classic)4.dp else 15.dp)
    val active=options.indexOfFirst {it.label==selected}
    var dragging by remember(options,selected,enabled){mutableStateOf<Int?>(null)}
    val touch=LocalTouch.current
    val choose by rememberUpdatedState(select)
    val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
    val index=dragging ?: active
    val position by animateFloatAsState(index.coerceAtLeast(0).toFloat(),tween(145),label="选项位置")
    BoxWithConstraints(modifier.fillMaxWidth().clip(track).background(if(native)panel.surface else colors.surfaceContainerHigh)
        .padding(3.dp).selectableGroup().pointerInput(options,enabled,rtl,touch){
            if(!enabled)return@pointerInput
            fun at(x:Float):Int {
                val logical=if(rtl)size.width-x else x
                return (logical/size.width.coerceAtLeast(1)*options.size).toInt().coerceIn(options.indices)
            }
            detectHorizontalDragGestures(onDragStart={dragging=at(it.x)},
                onHorizontalDrag={change,_->
                    change.consume()
                    val next=at(change.position.x)
                    if(next!=dragging)touch?.play(TouchCue.Detent)
                    dragging=next
                },
                onDragCancel={dragging=null},onDragEnd={
                    val target=dragging
                    dragging=null
                    if(target!=null)choose(options[target].label)
                })
        }){
        val cell=maxWidth/options.size
        if(index>=0)Box(Modifier.matchParentSize()){
            Spacer(Modifier.offset {IntOffset((cell*position).roundToPx(),0)}.width(cell).fillMaxHeight().background(if(native)panel.surfaceContainer else colors.primaryContainer,thumb)
                .then(if(native)Modifier.border(1.dp,panel.onSurface.copy(alpha=.10f),thumb) else Modifier.border(1.dp,colors.primary.copy(alpha=.17f),thumb)))
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            options.forEachIndexed {i,option->
                val ink=when{!enabled->colors.onSurface.copy(alpha=.38f);native && i==index->panel.onBackground;native->panel.onSurfaceVariantSummary;i==index->colors.onPrimaryContainer;else->colors.onSurfaceVariant}
                val hide=iconOnly && option.icon!=null
                Box(Modifier.weight(1f)){
                    IconHint(option.label,hide && enabled){
                        Column(Modifier.fillMaxWidth().clip(thumb).selectable(i==active,enabled=enabled,role=Role.RadioButton){if(i!=active)touch?.play(TouchCue.Detent);choose(option.label)}
                            .then(if(hide)Modifier.semantics {contentDescription=option.label} else Modifier)
                            .heightIn(min=48.dp).padding(horizontal=2.dp,vertical=4.dp),
                            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                            if(option.icon!=null)Glyph(option.icon,if(hide)22 else 17,tint=ink)
                            if(!hide)Text(option.label,color=ink,style=MaterialTheme.typography.labelMedium,
                                textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun SettingSlider(title:String,value:Int,range:IntRange,format:(Int)->String={it.toString()},change:(Int)->Unit){
    val touch=LocalTouch.current
    val current=value.coerceIn(range)
    if(LocalSettingsUi.current){
        top.yukonga.miuix.kmp.preference.SliderPreference(current.toFloat(),{v->
            val next=v.roundToInt().coerceIn(range)
            if(next!=current){
                touch?.play(if(next==range.first || next==range.last)TouchCue.Limit else TouchCue.Detent)
                change(next)
            }
        },title=title,valueText=format(current),valueRange=range.first.toFloat()..range.last.toFloat(),steps=range.last-range.first-1,
            showKeyPoints=true,hapticEffect=top.yukonga.miuix.kmp.basic.SliderDefaults.SliderHapticEffect.None,
            modifier=Modifier.fillMaxWidth().semantics {contentDescription=title;stateDescription=format(current)})
        return
    }
    Column(Modifier.fillMaxWidth()){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(title,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
            Text(format(current),color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.labelLarge)
        }
        val state=remember(range){SliderState(current.toFloat(),range.last-range.first-1,range.first.toFloat()..range.last.toFloat())}
        state.value=current.toFloat()
        val colors=MaterialTheme.colorScheme
        Slider(state=state,onValueChange={v->val next=v.roundToInt();if(next!=current){
            touch?.play(if(next==range.first || next==range.last)TouchCue.Limit else TouchCue.Detent)
            change(next)
        }},
            colors=SliderDefaults.colors(inactiveTrackColor=colors.surfaceContainerHighest,inactiveTickColor=colors.outline),
            modifier=Modifier.fillMaxWidth().semantics {contentDescription=title;stateDescription=format(current)})
    }
}

@Composable fun ToggleRow(title:String,checked:Boolean,enabled:Boolean=true,toggle:(Boolean)->Unit){
    val touch=LocalTouch.current
    if(LocalSettingsUi.current){
        SettingsSwitch(title,checked,enabled,change=toggle)
        return
    }
    Row(Modifier.fillMaxWidth().toggleable(checked,enabled=enabled,role=Role.Switch,onValueChange={next->
        if(next){toggle(true);touch?.play(TouchCue.On)} else {touch?.play(TouchCue.Off);toggle(false)}
    })
        .heightIn(min=52.dp).padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
        Text(title,Modifier.weight(1f),color=MaterialTheme.colorScheme.onSurface.copy(alpha=if(enabled)1f else .5f))
        Switch(checked=checked,onCheckedChange=null,enabled=enabled)
    }
}
