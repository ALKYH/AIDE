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

internal val glyphs=mapOf(
    "tools" to "M4 3 H9 Q10 3 10 4 V9 Q10 10 9 10 H4 Q3 10 3 9 V4 Q3 3 4 3 Z M15 3 H20 Q21 3 21 4 V9 Q21 10 20 10 H15 Q14 10 14 9 V4 Q14 3 15 3 Z M4 14 H9 Q10 14 10 15 V20 Q10 21 9 21 H4 Q3 21 3 20 V15 Q3 14 4 14 Z M14 17.5 H21 M17.5 14 V21",
    "fillDraft" to "M20 5 V12 Q20 15 17 15 H4 M9 10 L4 15 L9 20",
    "keyboard" to "M4 5 H20 Q22 5 22 7 V17 Q22 19 20 19 H4 Q2 19 2 17 V7 Q2 5 4 5 Z M6 9 h.25 M10 9 h.25 M14 9 h.25 M18 9 h.25 M6 12 h.25 M10 12 h.25 M14 12 h.25 M18 12 h.25 M8 15.5 H16",
    "returnApp" to "M10 4 H5 Q3 4 3 6 V18 Q3 20 5 20 H19 Q21 20 21 18 V16 M8 11 H15 Q20 11 20 6 V4 M12 7 L8 11 L12 15",
    "refresh" to "M20 10 A8 8 0 1 0 20 15 M20 4 V10 H14",
    "collapse" to "M4 10 H10 V4 M20 14 H14 V20 M10 10 L4 4 M14 14 L20 20",
    "dockClose" to "M6 5 L12 11 L18 5 M5 16 H19 A2 2 0 0 1 19 20 H5 A2 2 0 0 1 5 16 Z",
    "dockOpen" to "M6 10 L12 4 L18 10 M5 16 H19 A2 2 0 0 1 19 20 H5 A2 2 0 0 1 5 16 Z",
    "warning" to "M12 3 L22 21 H2 Z M12 9 V14 M12 17 V17.5",
    "lock" to "M5 10 H19 V21 H5 Z M8 10 V7 A4 4 0 0 1 16 7 V10 M12 14 V17",
    "auto" to "M12 3 A9 9 0 1 0 12 21 A9 9 0 1 0 12 3 Z M12 3 V21 M15 5 V19 M18 8 V16",
    "sun" to "M16 12 A4 4 0 1 1 8 12 A4 4 0 1 1 16 12 Z M12 2 V5 M12 19 V22 M2 12 H5 M19 12 H22 M5 5 L7 7 M17 17 L19 19 M5 19 L7 17 M17 7 L19 5",
    "moon" to "M19.8 14.4 A8 8 0 0 1 9.6 4.2 A8.5 8.5 0 1 0 19.8 14.4 Z",
    "drop" to "M12 2 Q5 10 5 15 A7 7 0 0 0 19 15 Q19 11 12 2 Z M8 15 Q8 18 11 18",
    "tiles" to "M3 4 H12 V12 H3 Z M16 4 H21 V12 H16 Z M3 16 H8 V21 H3 Z M12 16 H21 V21 H12 Z",
    "classic" to "M3 4 H21 V20 H3 Z M3 9 H21 M7 13 H17 M7 16 H14",
    "device" to "M7 2 H17 Q19 2 19 4 V20 Q19 22 17 22 H7 Q5 22 5 20 V4 Q5 2 7 2 Z M10 18 H14",
    "cloud" to "M6 18 A5 5 0 0 1 6 8 A7 7 0 0 1 19 9 A4.5 4.5 0 0 1 18.5 18 Z",
    "undo" to "M9 5 L4 10 L9 15 M5 10 H14 A6 6 0 0 1 14 22",
    "redo" to "M15 5 L20 10 L15 15 M19 10 H10 A6 6 0 0 0 10 22",
    "indent" to "M4 5 H20 M4 19 H20 M11 10 H20 M11 14 H20 M4 9 L7 12 L4 15",
    "close" to "M5 5 L19 19 M19 5 L5 19",
    "assistant" to "M20.6 11.8 Q20.5 19 12 19 H8 L3 22 L4 16 Q2 14 2 10.5 Q2 3 11 3 H12.5 M17.8 1.8 L19.2 5.6 L23 7 L19.2 8.4 L17.8 12.2 L16.4 8.4 L12.6 7 L16.4 5.6 Z M7 12 H11",
    "chat" to "M21 11 Q21 18 13 19 H8 L3 22 L4 16 Q2 14 2 10 Q2 3 12 3 Q21 3 21 11 Z",
    "files" to "M3 6 H9 L11 8 H21 V19 H3 Z",
    "copy" to "M9 8 H19 Q21 8 21 10 V20 Q21 22 19 22 H9 Q7 22 7 20 V10 Q7 8 9 8 Z M3 16 V4 Q3 2 5 2 H15",
    "workflow" to "M3 4 Q3 3 4 3 H9 Q10 3 10 4 V9 Q10 10 9 10 H4 Q3 10 3 9 Z M14 15 Q14 14 15 14 H20 Q21 14 21 15 V20 Q21 21 20 21 H15 Q14 21 14 20 Z M6.5 10 V14 Q6.5 17.5 10 17.5 H14",
    "flowClock" to "M21 12 A9 9 0 1 1 3 12 A9 9 0 1 1 21 12 M12 7 V12 L15.5 14",
    "release" to "M12 16 V3 M7 8 L12 3 L17 8 M4 15 V21 H20 V15",
    "settings" to "M3 6 H9 M14 6 H21 M3 12 H15 M19 12 H21 M3 18 H6 M11 18 H21 M9 3 V9 M16 9 V15 M8 15 V21",
    "graph" to "M7 5 V19 M7 15 Q17 15 17 7 M5 3 H9 V7 H5 Z M15 3 H19 V7 H15 Z M5 17 H9 V21 H5 Z",
    "code" to "M8 6 L2 12 L8 18 M16 6 L22 12 L16 18 M14 3 L10 21",
    "up" to "M6 15 L12 9 L18 15", "down" to "M6 9 L12 15 L18 9", "right" to "M9 6 L15 12 L9 18", "back" to "M15 5 L8 12 L15 19",
    "plus" to "M12 4 V20 M4 12 H20", "send" to "M12 20 V4 M5 11 L12 4 L19 11",
    "mic" to "M9 5 A3 3 0 0 1 15 5 V11 A3 3 0 0 1 9 11 Z M5 10 V11 A7 7 0 0 0 19 11 V10 M12 18 V22 M9 22 H15",
    "stop" to "M7 5 H17 Q19 5 19 7 V17 Q19 19 17 19 H7 Q5 19 5 17 V7 Q5 5 7 5 Z",
    "pause" to "M8 5 V19 M16 5 V19",
    "trash" to "M4 6 H20 M9 6 V3 H15 V6 M6 6 L7 20 Q7 21 8 21 H16 Q17 21 17 20 L18 6 M10 10 V17 M14 10 V17",
    "queue" to "M4 5 H20 M4 12 H16 M4 19 H12 M17 16 L21 19 L17 22",
    "steer" to "M4 17 H11 Q14 17 14 14 V7 M9 11 L14 6 L19 11",
    "expand" to "M14 4 H20 V10 M20 4 L13 11 M10 20 H4 V14 M4 20 L11 13",
    "compact" to "M4 3 L9 8 M4 8 H9 V3 M20 21 L15 16 M20 16 H15 V21 M6 13 H18",
    "diff" to "M4 5 H14 M9 2 V8 M10 16 H20 M4 21 L20 5",
    "history" to "M3 10 Q4 3 12 3 Q21 3 21 12 Q21 21 12 21 Q7 21 4 17 M2 5 V11 H8 M12 7 V12 L16 15",
    "skill" to "M12 2 L14.8 9.2 L22 12 L14.8 14.8 L12 22 L9.2 14.8 L2 12 L9.2 9.2 Z",
    "picture" to "M6 3 H18 Q21 3 21 6 V18 Q21 21 18 21 H6 Q3 21 3 18 V6 Q3 3 6 3 Z M3 16 L8 11 L13 16 L16 13 L21 18 M16 7 A1.5 1.5 0 1 0 16 10 A1.5 1.5 0 1 0 16 7",
    "clip" to "M20 11 L11.5 19.5 A6 6 0 0 1 3 11 L12 2 A4 4 0 0 1 17.66 7.66 L8.6 16.72 A2 2 0 0 1 5.77 13.89 L14 5.66",
    "file" to "M5 2 H14 L19 7 V22 H5 Z M14 2 V8 H19 M8 13 H16 M8 17 H14",
    "check" to "M3 12 L9 18 L21 5", "term" to "M6 4 H18 Q22 4 22 8 V16 Q22 20 18 20 H6 Q2 20 2 16 V8 Q2 4 6 4 Z M6.5 9 L9.5 12 L6.5 15 M12.5 15 H17",
    "info" to "M12 21 A9 9 0 1 0 12 3 A9 9 0 0 0 12 21 Z M12 11 V16 M12 7 V8",
    "effort" to "M3 7 H7 M13 7 H21 M7 7 A3 3 0 1 0 13 7 A3 3 0 1 0 7 7 M3 17 H11 M17 17 H21 M11 17 A3 3 0 1 0 17 17 A3 3 0 1 0 11 17",
    "model" to "M12 2 L21 7 V17 L12 22 L3 17 V7 Z M3 7 L12 12 L21 7 M12 12 V22",
    "save" to "M3 3 H17 L21 7 V21 H3 Z M7 3 V9 H16 V3 M7 21 V14 H17 V21",
    "search" to "M17 11 A6 6 0 1 1 5 11 A6 6 0 1 1 17 11 M16 16 L22 22",
    "more" to "M5 11 h1 v2 H5 Z M11.5 11 h1 v2 h-1 Z M18 11 h1 v2 h-1 Z",
    "play" to "M6 3 L21 12 L6 21 Z", "book" to "M3 4 H10 L12 6 L14 4 H21 V19 H14 L12 21 L10 19 H3 Z M12 6 V20")

// Only the fixed, app-owned glyph vocabulary is cached; outlines are never mutated after parsing.
private val glyphPaths=mutableMapOf<String,androidx.compose.ui.graphics.Path>()
private val glyphStroke=Stroke(1.7f,cap=StrokeCap.Round,join=StrokeJoin.Round)

@Composable fun Glyph(name:String, size:Int=22, description:String?=null, tint:Color=LocalContentColor.current) {
    val path=remember(name){glyphPaths.getOrPut(name){PathParser().parsePathString(glyphs.getValue(name)).toPath()}}
    Canvas(Modifier.size(size.dp).then(if(description==null) Modifier else Modifier.semantics {contentDescription=description})) {
        scale(this.size.width/24f,this.size.height/24f,androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(path,tint,style=if(name=="stop")Fill else glyphStroke)
        }
    }
}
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
