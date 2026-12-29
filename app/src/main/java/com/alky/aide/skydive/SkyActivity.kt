package com.alky.aide

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import org.json.JSONObject

/** Standalone entry. Never take commands, credentials or sharing grants from the launch intent. */
class SkyActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        if(getSharedPreferences("studio",MODE_PRIVATE).usePhoneDisplay()){
            startActivity(android.content.Intent(this,Studio::class.java).setAction(android.content.Intent.ACTION_SEND)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
            return
        }
        if(SkyDeviceService.reveal(this)){
            finish()
            return
        }
        enableEdgeToEdge()
        val settings=getSharedPreferences("studio",MODE_PRIVATE)
        val session=ViewModelProvider(this)[ModelSession::class.java]
        setContent {
            val appearance by pref(settings,"theme","跟随系统")
            val dark=when(appearance){"深色"->true;"浅色"->false;else->isSystemInDarkTheme()}
            val endpoint by pref(settings,"url","")
            val model by pref(settings,"model","")
            val alternatives by pref(settings,"modelList",model)
            val selected by pref(settings,"chatModel",model.ifBlank {offlineModel})
            val engineName by pref(settings,"modelEngine",ModelEngine.Native.name)
            val engine=ModelEngine.entries.firstOrNull {it.name==engineName} ?: ModelEngine.Native
            val capabilities by pref(settings,"modelCapabilities."+chatDigest(endpoint),"{}")
            val levels=remember(capabilities,selected){
                val list=runCatching {JSONObject(capabilities).optJSONArray(selected)}.getOrNull()
                if(list==null)emptyList() else List(list.length()){list.optString(it)}
            }
            var page by rememberSaveable {mutableStateOf("")}
            AideTheme(settings,dark){
                Surface(Modifier.fillMaxSize()){
                    if(page.isEmpty()){
                        DeviceSkyLauncher("",null,settings,engine,selected,endpoint,levels,
                            {session.key(this@SkyActivity,endpoint)},::finish,{}, {page=it},standalone=true)
                    }else Box(Modifier.safeDrawingPadding()){
                        fun back(){if(page==phonePage)finish() else page=phonePage}
                        BackHandler {back()}
                        SettingsPageLayout(page,::back){
                            if(page==phonePage)PhoneSettings(settings,{page=it}){page=""}
                            else if(page=="语音识别")SpeechSettings()
                            else ModelSettings(endpoint,model,alternatives,selected,engine,session,{
                                settings.edit().putString("chatModel",offlineModel).apply()
                                page=phonePage
                            },{
                                settings.edit().putString("url","").putString("model","").putString("modelList","")
                                    .putString("chatModel",offlineModel).remove("modelEngine").apply()
                            }){url,id,choices,provider->
                                settings.edit().putString("url",url).putString("model",id).putString("modelList",choices)
                                    .putString("chatModel",id).putString("modelEngine",provider.name).apply()
                                page=phonePage
                            }
                        }
                    }
                }
            }
        }
    }
}
