package com.alky.aide

import android.content.SharedPreferences
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

/** A miniature editor with a terminal and an assistant. Drawn once, no continuous shader. */
@Composable internal fun WelcomeArtwork(compact: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val accent by animateColorAsState(scheme.primary,tween(320),label="预览色")
    val paper = scheme.surfaceContainer
    val frosted = LocalDisplay.current.style == VisualStyle.GLASS
    val corner = when (LocalDisplay.current.style) {
        VisualStyle.GLASS -> 23f
        VisualStyle.MATERIAL3 -> 15f
        VisualStyle.CLASSIC -> 6f
    }
    val round by animateFloatAsState(corner,tween(320),label="窗口圆角")
    val entry = remember { Animatable(0f) }
    LaunchedEffect(Unit) { entry.animateTo(1f,spring(dampingRatio=.78f,stiffness=120f)) }
    Box(Modifier.fillMaxWidth().height(if(compact) 78.dp else 144.dp)
        .requiredHeight(144.dp).graphicsLayer {
            scaleX = if(compact) .56f else 1f
            scaleY = scaleX
        }.clearAndSetSemantics {},contentAlignment=Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val pitch=14.dp.toPx()
            for (i in -12..12) for (j in -4..4) {
                val weight=(1f - i*i/155f - j*j/24f).coerceAtLeast(0f)
                if(weight>0)drawCircle(accent.copy(alpha=.25f*weight),1.dp.toPx(),center+Offset(pitch*i,pitch*j))
            }
        }
        val shape = RoundedCornerShape(round.dp)
        Column(Modifier.size(167.dp,110.dp).graphicsLayer {
            rotationZ=-5f*entry.value
            scaleX=.88f+.12f*entry.value
            scaleY=scaleX
            shadowElevation=9.dp.toPx()
            this.shape=shape
            ambientShadowColor=accent
            spotShadowColor=accent
        }.background(Brush.linearGradient(listOf(paper,lerp(paper,accent,.13f))),shape)
            .border(1.dp,Color.White.copy(alpha=if(frosted).44f else .12f),shape).padding(17.dp)) {
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                repeat(3) { Spacer(Modifier.size(6.dp).background(accent.copy(alpha=.9f-it*.27f),CircleShape)) }
            }
            Spacer(Modifier.height(11.dp))
            Canvas(Modifier.fillMaxSize()) {
                fun line(row:Int, start:Float, length:Float, color:Color) {
                    val y=6.dp.toPx()+row*12.dp.toPx()
                    drawLine(color,Offset(size.width*start,y),Offset(size.width*(start+length),y),
                        strokeWidth=5.dp.toPx(),cap=StrokeCap.Round)
                }
                val muted=accent.copy(alpha=.26f)
                val ink=scheme.onSurface.copy(alpha=.56f)
                line(0,0f,.15f,accent); line(0,.22f,.36f,ink)
                line(1,.12f,.18f,muted); line(1,.37f,.38f,accent)
                line(2,.12f,.30f,ink); line(2,.49f,.18f,muted)
                line(3,.12f,.13f,accent); line(3,.32f,.23f,muted)
                line(4,0f,.14f,muted)
            }
        }
        Box(Modifier.graphicsLayer {
            translationX=(-91).dp.toPx()*entry.value
            translationY=26.dp.toPx()*entry.value
            rotationZ=-12f*entry.value
            alpha=entry.value.coerceIn(0f,1f)
        }.size(59.dp).background(Brush.linearGradient(listOf(accent,lerp(accent,scheme.onSurface,.35f))),shape),
            contentAlignment=Alignment.Center) { Glyph("term",32,tint=scheme.onPrimary) }
        Box(Modifier.graphicsLayer {
            translationX=87.dp.toPx()*entry.value
            translationY=(-24).dp.toPx()*entry.value
            rotationZ=13f*entry.value
            alpha=entry.value.coerceIn(0f,1f)
        }.size(69.dp).background(Brush.linearGradient(listOf(lerp(accent,Color.White,.38f),accent)),shape)
            .border(1.dp,Color.White.copy(alpha=.36f),shape),contentAlignment=Alignment.Center) {
            Glyph("skill",36,tint=scheme.onPrimary)
            Box(Modifier.offset(17.dp,(-14).dp)) { Glyph("skill",12,tint=scheme.onPrimary) }
        }
    }
}

@Composable internal fun GuideAppearance(settings: SharedPreferences) {
    var theme by pref(settings,"theme","跟随系统")
    var style by pref(settings,"visualStyle",VisualStyle.GLASS.name)
    var touch by pref(settings,"interactionHaptics","开")
    SettingsCard {
        SettingsForm {
            PreferenceRail(listOf(RailOption("跟随系统","auto"),RailOption("浅色","sun"),RailOption("深色","moon")),theme) { theme=it }
        }
        SettingsChoice(uiString(R.string.pref_interface_style),VisualStyle.entries.map { it.title },LocalDisplay.current.style.title,optionLabel=::prefLabel) { choice ->
            style=VisualStyle.entries.first { it.title==choice }.name
        }
        GuideAccent(settings)
        SettingsSwitch(uiString(R.string.pref_haptics),touch=="开") { touch=if(it)"开" else "关" }
    }
}

@Composable private fun GuideAccent(settings: SharedPreferences) {
    var palette by pref(settings,"palette","AIDE")
    val haptics = LocalTouch.current
    val choices=remember { palettes.keys.toList()+listOfNotNull("系统".takeIf { Build.VERSION.SDK_INT>=31 }) }
    val swatches: @Composable () -> Unit = {
        Row(Modifier.selectableGroup(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
            for (name in choices) {
                val selected = palette == name
                val ink = palettes[name]?.let { Color(0xff000000.toInt() or it.toInt(16)) }
                val fill = if (ink==null) Brush.sweepGradient(listOf(Color(0xff54b892),Color(0xff79aff2),
                    Color(0xffc992df),Color(0xffedab68),Color(0xff54b892))) else SolidColor(ink)
                Box(Modifier.size(42.dp,48.dp).clip(CircleShape).selectable(selected,role=Role.RadioButton) {
                    haptics?.play(TouchCue.Detent)
                    palette=name
                }.semantics { contentDescription=if(name=="系统")uiString(R.string.pref_dynamic_system_colors) else uiString(R.string.pref_accent_option, prefLabel(name)) },
                    contentAlignment=Alignment.Center) {
                    val border by animateColorAsState(if(selected)MaterialTheme.colorScheme.primary else Color.Transparent,
                        tween(180),label="颜色选择")
                    Box(Modifier.size(38.dp).border(2.dp,border,CircleShape).padding(5.dp).background(fill,CircleShape),
                        contentAlignment=Alignment.Center) {
                        if(selected) Glyph("check",17,tint=Color.White)
                    }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp)) {
        val labelWidth = (60 * LocalDensity.current.fontScale).dp
        if(maxWidth < labelWidth + (44 * choices.size).dp) {
            Column {
                Text(uiString(R.string.pref_accent_color),style=MaterialTheme.typography.bodyLarge)
                swatches()
            }
        } else {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(uiString(R.string.pref_accent_color),Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge)
                swatches()
            }
        }
    }
}
