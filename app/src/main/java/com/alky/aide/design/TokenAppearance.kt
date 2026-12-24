package com.alky.aide

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.theme.MiuixTheme

// One preference for the four sliders. No settings writes or theme changes per frame.
internal const val tokenStyleKey="chatTokenStyle"
internal val LocalTokenPrefs=staticCompositionLocalOf<SharedPreferences?> {null}

@Composable internal fun TokenAppearance(store:SharedPreferences){
    var enabled by pref(store,"chatTokenFlow","关")
    var reveal by remember {mutableStateOf(false)}
    SettingsSection("可视化"){
        SettingsSwitch("对话 Token 流",enabled=="开",summary="背景像素随输入和输出流动，用量为实时估算。"){
            reveal=it
            enabled=if(it)"开" else "关"
        }
        PanelExpansion(enabled=="开"){
            val target=remember {BringIntoViewRequester()}
            val inset=with(LocalDensity.current){(LocalDockInset.current+16.dp).toPx()}
            var height by remember {mutableIntStateOf(0)}
            LaunchedEffect(reveal){
                if(reveal){
                    delay(300)
                    target.bringIntoView(Rect(0f,0f,1f,height+inset))
                    reveal=false
                }
            }
            Column(Modifier.fillMaxWidth().onSizeChanged {height=it.height}.bringIntoViewRequester(target)){
                TokenSliders(store){reveal=true}
            }
        }
    }
}

@Composable private fun TokenSliders(store:SharedPreferences,reveal:()->Unit){
    var style by remember(store){mutableStateOf(TokenStyle.decode(store.getString(tokenStyleKey,null)))}
    fun save(){
        if(TokenStyle.decode(store.getString(tokenStyleKey,null))!=style)
            store.edit().putString(tokenStyleKey,style.encode()).apply()
    }
    LaunchedEffect(style){delay(180);save()}
    DisposableEffect(store){onDispose {save()}}
    val colors=MaterialTheme.colorScheme
    val (up,down)=remember(colors){tokenHues(colors.primary,colors.tertiary,colors.background.luminance()<.45f)}
    var visible by remember {mutableStateOf(false)}
    Box(Modifier.padding(horizontal=16.dp,vertical=4.dp).fillMaxWidth().height(136.dp)
        .clip(RoundedCornerShape(18.dp)).background(colors.surface)
        .onGloballyPositioned {visible=it.boundsInWindow().height>0f}
        .semantics {contentDescription="Token 流实时预览"}){
        if(visible && LocalPanelActive.current)TokenLayer(null,style)
        Row(Modifier.align(Alignment.Center).clip(RoundedCornerShape(24.dp))
            .background(colors.surface.copy(alpha=.86f)).padding(horizontal=13.dp,vertical=7.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
            Glyph("up",15,tint=up)
            Text("输入",style=MiuixTheme.textStyles.footnote1,color=colors.onSurface)
            Spacer(Modifier.width(6.dp))
            Glyph("down",15,tint=down)
            Text("输出",style=MiuixTheme.textStyles.footnote1,color=colors.onSurface)
        }
        Box(Modifier.align(Alignment.TopEnd)){ActionIcon("refresh","重置可视化参数",style!=TokenStyle()){style=TokenStyle()}}
    }
    var page by androidx.compose.runtime.saveable.rememberSaveable {mutableIntStateOf(0)}
    top.yukonga.miuix.kmp.basic.TabRowWithContour(listOf("像素样式","流量与速度"),page,
        onTabSelected={page=it;reveal()},modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),height=38.dp)
    PanelSwap(page,Modifier.fillMaxWidth(),direction={from,to->to-from}){shown->
        Column(Modifier.fillMaxWidth()){
            if(shown==0){
                SettingSlider("像素大小",style.pitch,TokenStyle.sizes,{"$it dp"}){style=style.copy(pitch=it)}
                SettingSlider("不透明度",style.opacity,TokenStyle.opacitySteps,{"${it*5}%"}){style=style.copy(opacity=it)}
                SettingSlider("拖尾长度",style.tail,TokenStyle.lengths,{"$it 格"}){style=style.copy(tail=it)}
            }else{
                SettingSlider("流动速度",style.rate,TokenStyle.rates,{"${it/10}.${it%10}×"}){style=style.copy(rate=it)}
                SettingSlider("Token 流倍率",style.gain,TokenStyle.gains,{"${it/4f}×"}){style=style.copy(gain=it)}
                SettingSlider("计量方式",style.bitShare,TokenStyle.blend,{
                    when(it){
                        0->"Token"
                        10->"bit"
                        else->"${100-it*10}% Token · ${it*10}% bit"
                    }
                }){style=style.copy(bitShare=it)}
                Text("倍率调节像素密度。Token 为实时估算，bit 按原生请求和响应正文或 AIDE 与 Codex 引擎间的实际读写量计算。",
                    Modifier.padding(start=16.dp,end=16.dp,bottom=14.dp),style=MiuixTheme.textStyles.footnote1,
                    color=MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
    }
}
