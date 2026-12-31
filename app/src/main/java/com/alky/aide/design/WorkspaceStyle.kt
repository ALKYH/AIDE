package com.alky.aide

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.theme.MiuixTheme

// Code needs more horizontal room than a reading column. Keep the page, bar,
// action strip and floating assistant on the same physical edges.
@Composable internal fun workspaceGutter()=if(LocalConfiguration.current.screenWidthDp<360)WorkbenchGutter else 18.dp

@Composable internal fun workspaceTitle()=MiuixTheme.textStyles.subtitle.copy(
    fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.15).sp)
@Composable internal fun workspaceBody()=chatBody().copy(lineHeight=20.sp,fontWeight=FontWeight.Medium)
@Composable internal fun workspaceMeta()=chatLabel()

@Composable internal fun workspaceShape()=when(LocalDisplay.current.style){
    VisualStyle.CLASSIC -> RoundedCornerShape(6.dp)
    VisualStyle.MATERIAL3 -> MaterialTheme.shapes.large
    VisualStyle.GLASS -> RoundedCornerShape(20.dp)
}

@Composable internal fun workspaceTabs()=with(MaterialTheme.colorScheme){
    top.yukonga.miuix.kmp.basic.TabRowDefaults.tabRowColors(
        backgroundColor=onSurface.copy(alpha=.055f),contentColor=onSurfaceVariant,
        selectedBackgroundColor=primary.copy(alpha=.15f),selectedContentColor=primary)
}

@Composable internal fun workspacePaper()=with(MaterialTheme.colorScheme){
    if(surface.luminance()<.45f || surfaceContainerLowest==background)surfaceContainerLow else surfaceContainerLowest
}

@Composable internal fun WorkspaceSurface(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){
    Surface(modifier.fillMaxWidth(),shape=workspaceShape(),color=workspacePaper()){
        Column(Modifier.fillMaxWidth(),content=content)
    }
}

@Composable internal fun WorkspaceIcon(icon:String,modifier:Modifier=Modifier,compact:Boolean=false,
    tint:Color=MaterialTheme.colorScheme.primary){
    val dark=MaterialTheme.colorScheme.surface.luminance()<.45f
    val shape=RoundedCornerShape(if(compact)9.dp else 11.dp)
    Box(modifier.size(if(compact)28.dp else 34.dp)
        .background(tint.copy(alpha=if(dark).15f else .092f),shape),contentAlignment=Alignment.Center){
        Glyph(icon,if(compact)16 else 19,tint=tint)
    }
}

@Composable internal fun WorkspaceFileIcon(name:String,directory:Boolean,modifier:Modifier=Modifier,compact:Boolean=false){
    val colors=MaterialTheme.colorScheme
    val dark=colors.surface.luminance()<.45f
    val type=remember(name,directory){if(directory)"" else name.substringAfterLast('.',"").lowercase()}
    val (icon,tint)=when {
        directory -> "files" to colors.primary
        type in kotlinFiles -> "code" to if(dark)Color(0xffcab4ff) else Color(0xff7654b3)
        type in mediaFiles -> "picture" to if(dark)Color(0xfff3b1c2) else Color(0xffab4768)
        type in dataFiles -> "code" to if(dark)Color(0xffefc285) else Color(0xff965913)
        type in sourceFiles -> "code" to if(dark)Color(0xff9bc9fa) else Color(0xff306da1)
        type=="md" || type=="mdx" -> "book" to if(dark)Color(0xff9bc9fa) else Color(0xff306da1)
        type=="sh" || type=="bash" -> "term" to colors.primary
        else -> "file" to colors.onSurfaceVariant
    }
    WorkspaceIcon(icon,modifier,compact,tint)
}
private val kotlinFiles=setOf("kt","kts")
private val mediaFiles=setOf("png","webp","jpg","jpeg","bmp","gif","svg","avif","heic")
private val dataFiles=setOf("xml","json","toml","yaml","yml","properties","ini","gradle")
private val sourceFiles=setOf("java","py","pyi","js","jsx","tsx","ts","rs","go","c","cc","cpp","cs","h","swift","dart","smali","css","html","vue","lua","sql")

@Composable internal fun WorkspaceBadge(text:String,modifier:Modifier=Modifier,
    tint:Color=MaterialTheme.colorScheme.primary){
    Text(text,modifier.background(tint.copy(alpha=.10f),RoundedCornerShape(9.dp))
        .padding(horizontal=8.dp,vertical=3.dp),color=tint,maxLines=1,overflow=TextOverflow.Ellipsis,
        style=workspaceMeta().copy(fontSize=11.sp,lineHeight=15.sp,fontWeight=FontWeight.SemiBold))
}

@Composable internal fun WorkspaceEmpty(icon:String,title:String,detail:String="",modifier:Modifier=Modifier){
    val colors=MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=24.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)){
        WorkspaceIcon(icon,Modifier.padding(bottom=4.dp))
        Text(title,style=workspaceBody(),color=colors.onSurface,textAlign=TextAlign.Center)
        if(detail.isNotBlank())Text(detail,style=workspaceMeta(),color=colors.onSurfaceVariant,textAlign=TextAlign.Center)
    }
}
