package com.alky.aide

import android.app.Activity
import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.res.stringResource

/** The foreground and UI-producing services share the same app locale. */
class AideApplication:Application(){
    override fun onCreate(){
        super.onCreate()
        if(!android.os.Process.isIsolated())ModelRetry.limit={
            ModelRetry.count(getSharedPreferences("studio",MODE_PRIVATE).getString(ModelRetry.key,null))
        }
        if(!android.os.Process.isIsolated() && getProcessName()==packageName){
            // A process death may leave local, non-replayable attachment copies.
            val started=System.currentTimeMillis()
            java.util.concurrent.ForkJoinPool.commonPool().execute {
                java.io.File(cacheDir,"turn-inputs").listFiles()?.filter {
                    it.isFile && it.name.startsWith("selected-") && it.lastModified()<started
                }?.forEach {it.delete()}
            }
        }
        AppLanguages.refresh(this)
    }
    override fun onConfigurationChanged(newConfig:Configuration){
        super.onConfigurationChanged(newConfig)
        AppLanguages.refresh(this)
    }
}

internal object AppLanguages {
    private const val prefs="ui-language"
    private const val key="languageTag"
    const val chinese="zh-Hans"
    const val english="en"
    @Volatile private var resources:Resources?=null

    fun selection(context:Context):String{
        val language=if(Build.VERSION.SDK_INT>=33)
            context.getSystemService(LocaleManager::class.java).applicationLocales.get(0)?.language
        else context.getSharedPreferences(prefs,0).getString(key,"").orEmpty().substringBefore('-')
        return when(language){"zh"->chinese;"en"->english;else->""}
    }

    fun localized(context:Context):Context{
        if(Build.VERSION.SDK_INT>=33 || android.os.Process.isIsolated())return context
        val tag=selection(context)
        if(tag.isEmpty())return context
        return context.createConfigurationContext(Configuration().apply {setLocales(LocaleList.forLanguageTags(tag))})
    }

    fun refresh(context:Context){resources=localized(context.applicationContext).resources}

    fun applyTo(activity:Activity,tag:String){
        require(tag.isEmpty() || tag==chinese || tag==english)
        if(tag==selection(activity))return
        if(Build.VERSION.SDK_INT>=33){
            activity.getSystemService(LocaleManager::class.java).applicationLocales=LocaleList.forLanguageTags(tag)
        }else{
            activity.getSharedPreferences(prefs,0).edit().putString(key,tag).apply()
            refresh(activity)
            activity.recreate()
        }
    }

    fun ready()=resources!=null
    fun current():Resources=checkNotNull(resources){"AIDE UI is not initialized"}
}

internal fun uiString(@StringRes id:Int,vararg args:Any):String =
    if(args.isEmpty())AppLanguages.current().getString(id) else AppLanguages.current().getString(id,*args)

internal const val languagePage="语言"
internal val LocalLanguageChangeAllowed=staticCompositionLocalOf {true}

@Composable internal fun LanguagePage(back:()->Unit){
    val activity=checkNotNull(LocalActivity.current)
    val enabled=LocalLanguageChangeAllowed.current
    val selected=AppLanguages.selection(activity)
    SettingsPageLayout(stringResource(R.string.aide_language),back){
        SettingsCard {
            val choices=listOf("" to stringResource(R.string.aide_system),AppLanguages.chinese to "简体中文",AppLanguages.english to "English")
            for((tag,label) in choices){
                SettingsAction(label,if(selected==tag)stringResource(R.string.aide_current) else null,enabled){
                    AppLanguages.applyTo(activity,tag)
                }
            }
        }
        if(!enabled)SettingsCard {SettingsInfo(stringResource(R.string.aide_wait),stringResource(R.string.aide_busy))}
    }
}
