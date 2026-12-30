package com.alky.aide

import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics

import android.content.SharedPreferences
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import java.util.Locale

internal enum class VisualStyle(val title:String) {
    GLASS("液态玻璃"), MATERIAL3("MD3"), CLASSIC("经典 MD")
}

@Immutable internal data class DisplayOptions(
    val style:VisualStyle=VisualStyle.GLASS,
    val glassLevel:Int=1,
    val navLabels:Boolean=true,
    val iconHints:Boolean=true,
    val predictiveBack:Boolean=true,
    val tokenFlow:Boolean=false
)
internal val LocalDisplay=staticCompositionLocalOf { DisplayOptions() }

// Lives above the workspace key. Keep only finished filters, never a source
// layer, shader builder, page callback or workspace. Each slot replaces its
// previous size so resizing a window or folding the composer stays bounded.
internal class StaticRenderEffects {
    private data class GlassKey(val size:IntSize,val light:Boolean,val level:Int,val density:Float,
        val selected:Boolean,val corner:Float,val blur:Float)
    private val glass=arrayOfNulls<Pair<GlassKey,RenderEffect>>(3)
    private val bands=arrayOfNulls<Pair<Int,Pair<RenderEffect,RenderEffect>>>(2)

    fun glass(size:IntSize,light:Boolean,level:Int,density:Float,selected:Boolean,corner:Float,
              blur:Float,create:()->RenderEffect?):RenderEffect? {
        val slot=when {selected->1;corner>0f->2;else->0}
        val key=GlassKey(size,light,level,density,selected,corner,blur)
        glass[slot]?.let {if(it.first==key)return it.second}
        return create()?.also {glass[slot]=key to it}
    }

    fun edges(compact:Boolean,height:Int,create:()->Pair<RenderEffect,RenderEffect>):Pair<RenderEffect,RenderEffect>{
        val slot=if(compact)1 else 0
        bands[slot]?.let {if(it.first==height)return it.second}
        return create().also {bands[slot]=height to it}
    }
}
internal val LocalStaticRenderEffects=staticCompositionLocalOf<StaticRenderEffects?> {null}

private val classicShapes=Shapes(
    extraSmall=RoundedCornerShape(2.dp),small=RoundedCornerShape(4.dp),medium=RoundedCornerShape(4.dp),
    large=RoundedCornerShape(8.dp),extraLarge=RoundedCornerShape(12.dp)
)
private val baseType=Typography()
private val classicType=baseType.copy(
    titleLarge=baseType.titleLarge.copy(fontSize=20.sp,fontWeight=FontWeight.Medium,letterSpacing=.15.sp),
    labelLarge=baseType.labelLarge.copy(letterSpacing=.5.sp)
)
private val paletteStyles = linkedMapOf(
    "原色" to null, "柔和" to com.materialkolor.PaletteStyle.TonalSpot,
    "鲜明" to com.materialkolor.PaletteStyle.Vibrant, "表现" to com.materialkolor.PaletteStyle.Expressive,
    "中性" to com.materialkolor.PaletteStyle.Neutral, "保真" to com.materialkolor.PaletteStyle.Fidelity,
    "单色" to com.materialkolor.PaletteStyle.Monochrome
)
internal val palettes=linkedMapOf("AIDE" to "14674F","海蓝" to "2168A5","鸢紫" to "8056A8","琥珀" to "A05B14")
internal fun accentHex(input:String):String? = input.trim().removePrefix("#").takeIf {
    it.matches(Regex("[0-9A-Fa-f]{6}"))
}?.uppercase(Locale.ROOT)
private fun color(hex:String)=Color(0xff000000.toInt() or hex.toInt(16))
private fun ink(surface:Color)=if(surface.luminance()>.179f)Color.Black else Color.White
private fun contrast(first:Color,second:Color):Float {
    val a=first.luminance();val b=second.luminance()
    return (maxOf(a,b)+.05f)/(minOf(a,b)+.05f)
}
internal fun readable(seed:Color,background:Color):Color {
    if(contrast(seed,background)>=4.5f)return seed
    val end=ink(background)
    var low=0f;var high=1f
    repeat(10){
        val mid=(low+high)/2
        if(contrast(lerp(seed,end,mid),background)>=4.5f)high=mid else low=mid
    }
    return lerp(seed,end,high)
}

internal fun accentScheme(base:ColorScheme,seed:Color,dark:Boolean):ColorScheme {
    val surface=lerp(if(dark)Color(0xff141414) else Color(0xfffcfbfa),seed,if(dark).045f else .025f)
    val primary=readable(seed,surface)
    val container=lerp(surface,seed,if(dark).40f else .18f)
    val secondary=readable(lerp(seed,Color.Gray,.55f),surface)
    val secondaryContainer=lerp(surface,secondary,.16f)
    val text=lerp(ink(surface),seed,.09f)
    fun layer(amount:Float)=lerp(surface,primary,amount)
    return base.copy(primary=primary,onPrimary=ink(primary),primaryContainer=container,onPrimaryContainer=readable(seed,container),
        secondary=secondary,onSecondary=ink(secondary),secondaryContainer=secondaryContainer,onSecondaryContainer=readable(secondary,secondaryContainer),
        surface=surface,onSurface=text,background=surface,onBackground=text,surfaceTint=primary,
        onSurfaceVariant=readable(secondary,surface),surfaceVariant=layer(.12f),surfaceContainerLowest=surface,
        surfaceContainerLow=layer(.045f),surfaceContainer=layer(.075f),surfaceContainerHigh=layer(.11f),surfaceContainerHighest=layer(.15f),
        outlineVariant=layer(.26f),inversePrimary=readable(seed,base.inverseSurface))
}

@Composable internal fun AideTheme(store:SharedPreferences,dark:Boolean,content:@Composable ()->Unit){
    val styleName by pref(store,"visualStyle",VisualStyle.GLASS.name)
    val strength by pref(store,"glassLevel","1")
    val labels by pref(store,"navLabels","开")
    val hints by pref(store,"iconHints","开")
    val back by pref(store,"predictiveBack","开")
    val tokens by pref(store,"chatTokenFlow","关")
    val palette by pref(store,"palette","AIDE")
    val hex by pref(store,"accentHex","14674F")
    val style=VisualStyle.entries.firstOrNull {it.name==styleName} ?: VisualStyle.GLASS
    val display=DisplayOptions(style,strength.toIntOrNull()?.coerceIn(0,2) ?: 1,labels=="开",hints=="开",back=="开",tokens=="开")
    val base=if(dark)studioDark else studioLight
    val context=LocalContext.current
    val preset by pref(store,"paletteStyle","原色")
    val variant=paletteStyles[preset]
    val seed=if(palette=="系统" && Build.VERSION.SDK_INT>=31)
        androidx.compose.ui.res.colorResource(android.R.color.system_accent1_500)
        else color(palettes[palette] ?: accentHex(hex) ?: "14674F")
    val scheme=when {
        variant!=null->com.materialkolor.rememberDynamicColorScheme(seedColor=seed,isDark=dark,style=variant)
        palette=="系统" && Build.VERSION.SDK_INT>=31->if(dark)dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        palette=="AIDE"->base
        else->remember(base,palette,hex){accentScheme(base,color(palettes[palette] ?: accentHex(hex) ?: "14674F"),dark)}
    }
    val scene=remember {GlassScene()}
    val filters=remember(scheme.surface,style,display.glassLevel,LocalDensity.current.density){StaticRenderEffects()}
    CompositionLocalProvider(LocalGlassScene provides scene,LocalStaticRenderEffects provides filters,
        LocalDisplay provides display,LocalTokenPrefs provides store){
        MaterialTheme(colorScheme=scheme,typography=if(style==VisualStyle.CLASSIC)classicType else baseType,
            shapes=if(style==VisualStyle.CLASSIC)classicShapes else Shapes(),
            motionScheme=if(style==VisualStyle.CLASSIC)MotionScheme.standard() else MotionScheme.expressive()){ AideMiuixTheme { AideHapticProvider(store,content) } }
    }
}

@Composable internal fun AppearanceSettings(store:SharedPreferences){
    var theme by pref(store,"theme","跟随系统")
    var style by pref(store,"visualStyle",VisualStyle.GLASS.name)
    var strength by pref(store,"glassLevel","1")
    var palette by pref(store,"palette","AIDE")
    var hex by pref(store,"accentHex","14674F")
    var labels by pref(store,"navLabels","开")
    var hints by pref(store,"iconHints","开")
    var back by pref(store,"predictiveBack","开")
    var preset by pref(store,"paletteStyle","原色")
    var touch by pref(store,"interactionHaptics","开")
    var dense by pref(store,"textHaptics","开")
    var editor by rememberSaveable {mutableStateOf(false)}
    var draft by rememberSaveable {mutableStateOf("")}
    val scheme=MaterialTheme.colorScheme
    SettingsSection(uiString(R.string.pref_display_1092)){
        SettingsChoice(uiString(R.string.pref_theme),listOf("跟随系统","浅色","深色"),theme,optionLabel=::prefLabel){theme=it}
        val selected=LocalDisplay.current.style
        SettingsChoice(uiString(R.string.pref_interface_style),VisualStyle.entries.map {it.title},selected.title,optionLabel=::prefLabel){name->
            style=VisualStyle.entries.first {it.title==name}.name
        }
        PanelExpansion(selected==VisualStyle.GLASS){
            val levels=listOf(uiString(R.string.pref_soft),uiString(R.string.pref_balanced),uiString(R.string.pref_clear_1095))
            SettingSlider(uiString(R.string.pref_glass_effect),LocalDisplay.current.glassLevel,0..2,{levels[it]}){strength=it.toString()}
        }
    }
    SettingsSection(uiString(R.string.pref_colors)){
        val automatic=uiString(R.string.pref_dynamic_system_colors)
        val custom=uiString(R.string.pref_custom_color)
        val options=palettes.keys.toList()+listOfNotNull(automatic.takeIf {Build.VERSION.SDK_INT>=31},custom)
        val selected=when(palette){"系统"->automatic;"自定义"->custom;else->palette}
        SettingsChoice(uiString(R.string.pref_accent_color),options,selected,startAction={
            Box(Modifier.padding(end=12.dp).size(22.dp).background(scheme.primary,CircleShape))
        },optionLabel=::prefLabel){name->
            when(name){
                automatic->palette="系统"
                custom->{draft="#"+hex;editor=true}
                else->palette=name
            }
        }
        PanelExpansion(palette=="自定义"){SettingsLink("sun",uiString(R.string.pref_edit_color),"#"+hex){draft="#"+hex;editor=true}}
        SettingsChoice(uiString(R.string.pref_palette_style),paletteStyles.keys.toList(),preset,optionLabel=::prefLabel){preset=it}
    }
    TokenAppearance(store)
    SettingsSection(uiString(R.string.pref_haptics_1101)){
        SettingsSwitch(uiString(R.string.pref_haptics),touch=="开"){touch=if(it)"开" else "关"}
        SettingsSwitch(uiString(R.string.pref_text_selection_and_typing_haptics),dense=="开",enabled=touch=="开"){dense=if(it)"开" else "关"}
    }
    SettingsSection(uiString(R.string.pref_navigation)){
        SettingsSwitch(uiString(R.string.pref_navigation_labels),labels=="开"){labels=if(it)"开" else "关"}
        SettingsSwitch(uiString(R.string.pref_show_hints_on_long_press),hints=="开"){hints=if(it)"开" else "关"}
        SettingsSwitch(uiString(R.string.pref_predictive_back),back=="开",enabled=Build.VERSION.SDK_INT>=34,
            summary=if(Build.VERSION.SDK_INT>=34)uiString(R.string.pref_swipe_in_from_the_edge_to) else uiString(R.string.pref_requires_android_14_or_later)){back=if(it)"开" else "关"}
    }
    DialogWhen(editor){
        val valid=accentHex(draft)
        WorkspaceDialog(onDismissRequest={editor=false},title=uiString(R.string.pref_custom_accent),text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Field(draft,{draft=it.take(16)},uiString(R.string.pref_hex_color))
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Box(Modifier.size(22.dp).background(valid?.let(::color) ?: scheme.surfaceVariant,CircleShape))
                    Text(uiString(R.string.pref_enter_six_rgb_digits_e_g),style=MaterialTheme.typography.bodySmall)
                }
            }
        },confirmButton={WorkbenchButton({if(valid!=null){hex=valid;palette="自定义";editor=false}},enabled=valid!=null){Text(uiString(R.string.pref_apply_color))}},
            dismissButton={WorkbenchButton({editor=false}){Text(uiString(R.string.pref_cancel))}})
    }
}
