package com.alky.aide

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.theme.MiuixTheme

// One reading column for messages, actions and the composer. Narrow workbench
// overlays already have their own container padding.
@Composable internal fun chatGutter()=with(LocalConfiguration.current){
    val width=screenWidthDp.dp
    maxOf(if(screenWidthDp<360)16.dp else 22.dp,(width-704.dp)/2)
}

@Composable internal fun chatBody()=MiuixTheme.textStyles.body1.copy(
    fontSize=14.sp,lineHeight=22.sp,letterSpacing=0.sp,fontWeight=FontWeight.Normal)

@Composable internal fun chatLabel()=MiuixTheme.textStyles.footnote1.copy(
    fontSize=12.sp,lineHeight=17.sp,letterSpacing=.15.sp,fontWeight=FontWeight.Medium)

@Composable internal fun chatTitle()=MiuixTheme.textStyles.title2.copy(
    fontSize=22.sp,lineHeight=30.sp,letterSpacing=(-.25).sp,fontWeight=FontWeight.SemiBold)
