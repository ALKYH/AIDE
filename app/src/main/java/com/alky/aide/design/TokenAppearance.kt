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
    SettingsSection(uiString(R.string.pref_visualization)){
        SettingsSwitch(uiString(R.string.pref_chat_token_flow),enabled=="开",summary=uiString(R.string.pref_brighter_upward_pixels_estimate_uncached_input)){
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
        .semantics {contentDescription=uiString(R.string.pref_live_token_flow_preview)}){
        if(visible && LocalPanelActive.current)TokenLayer(null,style)
        Row(Modifier.align(Alignment.Center).clip(RoundedCornerShape(24.dp))
            .background(colors.surface.copy(alpha=.86f)).padding(horizontal=13.dp,vertical=7.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
            Glyph("up",15,tint=up)
            Text(uiString(R.string.pref_input),style=MiuixTheme.textStyles.footnote1,color=colors.onSurface)
            Spacer(Modifier.width(6.dp))
            Glyph("down",15,tint=down)
            Text(uiString(R.string.pref_output),style=MiuixTheme.textStyles.footnote1,color=colors.onSurface)
        }
        Box(Modifier.align(Alignment.TopEnd)){ActionIcon("refresh",uiString(R.string.pref_reset_visualization),style!=TokenStyle()){style=TokenStyle()}}
    }
    var page by androidx.compose.runtime.saveable.rememberSaveable {mutableIntStateOf(0)}
    top.yukonga.miuix.kmp.basic.TabRowWithContour(listOf(uiString(R.string.pref_pixels),uiString(R.string.pref_flow_and_speed)),page,
        onTabSelected={page=it;reveal()},modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),height=38.dp)
    PanelSwap(page,Modifier.fillMaxWidth(),direction={from,to->to-from}){shown->
        Column(Modifier.fillMaxWidth()){
            if(shown==0){
                SettingSlider(uiString(R.string.pref_pixel_size),style.pitch,TokenStyle.sizes,{"$it dp"}){style=style.copy(pitch=it)}
                SettingSlider(uiString(R.string.pref_opacity),style.opacity,TokenStyle.opacitySteps,{"${it*5}%"}){style=style.copy(opacity=it)}
                SettingSlider(uiString(R.string.pref_trail_length),style.tail,TokenStyle.lengths,{uiString(R.string.pref_cells, it)}){style=style.copy(tail=it)}
            }else{
                SettingSlider(uiString(R.string.pref_speed),style.rate,TokenStyle.rates,{"${it/10}.${it%10}×"}){style=style.copy(rate=it)}
                SettingSlider(uiString(R.string.pref_scale),style.bitShare,TokenStyle.blend,{
                    when(it){
                        0->uiString(R.string.pref_estimated_tokens)
                        10->uiString(R.string.pref_actual_bits)
                        else->"${100-it*10}% Token · ${it*10}% bit"
                    }
                }){style=style.copy(bitShare=it)}
                Text(uiString(R.string.pref_slide_from_estimated_tokens_to_actual),
                    Modifier.padding(start=16.dp,end=16.dp,bottom=14.dp),style=MiuixTheme.textStyles.footnote1,
                    color=MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
    }
}
