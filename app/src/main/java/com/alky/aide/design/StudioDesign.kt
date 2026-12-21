package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

val studioLight = lightColorScheme(
    primary=Color(0xff14674f), onPrimary=Color.White, primaryContainer=Color(0xffceefdf),
    onPrimaryContainer=Color(0xff113e2e), secondary=Color(0xff51635b), secondaryContainer=Color(0xffe3ede7),
    background=Color(0xfff9faf7), surface=Color(0xfff9faf7), onSurface=Color(0xff18251e),
    surfaceContainerLowest=Color.White, surfaceContainerLow=Color(0xfff1f4ef),
    surfaceContainer=Color(0xffebefe9), surfaceContainerHigh=Color(0xffe5ebe5), outlineVariant=Color(0xffcdd6ce))
val studioDark = darkColorScheme(primary=Color(0xff8bd7b5), primaryContainer=Color(0xff21533f),
    onPrimaryContainer=Color(0xffcef7df), background=Color(0xff111814), surface=Color(0xff111814),
    surfaceContainerLow=Color(0xff19221c), surfaceContainer=Color(0xff202b24), surfaceContainerHigh=Color(0xff29342d))

@Composable fun Glyph(name:String, size:Int=22, description:String?=null, tint:Color=LocalContentColor.current) =
    StudioGlyph(name, size, description, tint)

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun IconHint(label:String,enabled:Boolean,content:@Composable ()->Unit){
    if(enabled && LocalDisplay.current.iconHints){
        top.yukonga.miuix.kmp.basic.TooltipBox(text=label,
            positioning=top.yukonga.miuix.kmp.basic.TooltipAnchorPosition.Above,content=content)
    }else content()
}
@Composable fun ActionIcon(icon:String,label:String,enabled:Boolean=true,onClick:()->Unit) {
    IconHint(label,enabled){WorkbenchIcon(icon,label,enabled,click=onClick)}
}
@Composable fun MenuRow(icon:String,title:String,detail:String="",click:()->Unit) {
    SettingsLink(icon,title,detail,open=click)
}
@Composable fun GroupCard(content:@Composable ColumnScope.()->Unit) {
    if(LocalSettingsUi.current)SettingsCard(content=content) else AidePanel(Modifier.fillMaxWidth()){Column(content=content)}
}
