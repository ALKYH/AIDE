package com.alky.aide

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.*

private fun Context.browse(address:String){
    runCatching {startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(address)))}.onFailure {
        android.widget.Toast.makeText(this,address,android.widget.Toast.LENGTH_LONG).show()
    }
}

@Composable internal fun AboutAide(back:()->Unit,go:(String)->Unit){
    val ctx=LocalContext.current
    val version=remember(ctx){AppUpdates.installed(ctx)}
    val full=remember(ctx){ctx.includesExtensions()}
    val prefs=remember(ctx){AppUpdates.store(ctx)}
    val metadata by pref(prefs,"latest","")
    val update=remember(metadata){AppUpdates.cached(ctx)}
    val colors=MaterialTheme.colorScheme
    val touch=LocalTouch.current
    val scope=rememberCoroutineScope()
    val pulse=remember {Animatable(0f)}
    var taps by rememberSaveable {mutableIntStateOf(0)}
    var unlocked by rememberSaveable {mutableStateOf(false)}
    SettingsPageLayout("关于",back){
        SettingsCard {
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(
                colors.primary.copy(.12f),colors.surface.copy(0f)))),contentAlignment=Alignment.Center){
                Canvas(Modifier.matchParentSize()){
                    val progress=pulse.value
                    if(progress>0f)repeat(32){i->
                        val angle=i*2*Math.PI/32
                        val radius=size.minDimension*(.16f+progress*(.48f+.1f*(i%4)))
                        drawCircle((if(i%2==0)colors.primary else colors.tertiary).copy(alpha=1-progress),
                            (2+i%3).dp.toPx(),center+Offset(cos(angle).toFloat(),sin(angle).toFloat())*radius)
                    }
                }
                Column(Modifier.padding(vertical=28.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Box(Modifier.clickable(role=Role.Button){
                        taps++
                        val win=taps%7==0
                        touch?.play(if(win)TouchCue.Success else TouchCue.Detent)
                        if(win)unlocked=true
                        scope.launch {pulse.snapTo(if(win)1f else .28f);pulse.animateTo(0f,tween(if(win)950 else 240))}
                    }.padding(16.dp)){
                        AideWordmark(Modifier.size(150.dp,44.dp).graphicsLayer{
                            scaleX=1f+pulse.value*.14f
                            scaleY=scaleX
                            rotationZ=pulse.value*7f
                        })
                    }
                    Text(uiString(R.string.aide_about_tagline),style=MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Text("v"+version.versionName+"  ·  "+version.longVersionCode+"  ·  "+
                        uiString(if(full)R.string.aide_full else R.string.aide_lite),
                        style=MaterialTheme.typography.labelMedium,color=colors.onSurfaceVariant)
                    PanelExpansion(unlocked){
                        Column(Modifier.padding(top=18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                            Text("Hello, World!",fontWeight=FontWeight.Bold,color=colors.primary)
                            Text(uiString(R.string.aide_surprise),style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        SettingsSection(uiString(R.string.aide_about_project)){
            SettingsLink("info",uiString(R.string.aide_author),"ALKYH"){ctx.browse("https://github.com/ALKYH")}
            SettingsLink("graph",uiString(R.string.aide_source),"ALKYH / AIDE · Apache 2.0"){ctx.browse(aideRepo)}
            SettingsLink("chat",uiString(R.string.aide_feedback),"GitHub Issues"){ctx.browse("$aideRepo/issues")}
        }
        SettingsSection(uiString(R.string.pref_app_info)){
            SettingsLink("release",prefLabel(updatePage),update?.let {"v"+it.version}.orEmpty()){go(updatePage)}
            SettingsLink("book",uiString(R.string.pref_open_source)){go("开源组件")}
            SettingsLink("settings",uiString(R.string.pref_app_info)){
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+ctx.packageName)))
            }
        }
    }
}

@Composable internal fun UpdateReminder(foreground:Boolean,available:Boolean,open:()->Unit){
    val ctx=LocalContext.current.applicationContext
    val prefs=remember(ctx){AppUpdates.store(ctx)}
    val frequency by pref(prefs,"frequency","daily")
    val unmetered by pref(prefs,"unmetered","off")
    val skipped by pref(prefs,"skip","")
    val lastPrompt by pref(prefs,"notified","")
    var pending by remember {mutableStateOf<AppRelease?>(null)}
    LaunchedEffect(foreground,frequency,unmetered){
        if(!foreground || frequency=="off")return@LaunchedEffect
        delay(6500)
        while(isActive){
            try {
                val next=AppUpdates.check(ctx,false) ?: AppUpdates.cached(ctx)
                if(next!=null && prefs.getString("notified",null)!=next.version)pending=next
            } catch(e:CancellationException){throw e}
              catch(_:Exception){ /* Automatic failures never interrupt a turn. */ }
            delay(3_600_000L)
        }
    }
    val release=pending?.takeIf {it.version!=skipped && it.version!=lastPrompt && frequency!="off" && foreground && available}
    if(release!=null){
        fun dismiss(){prefs.edit().putString("notified",release.version).apply();pending=null}
        WorkspaceDialog({dismiss()},uiString(R.string.aide_new_version,release.version),
            text={Text(uiString(R.string.aide_update_reminder))},
            confirmButton={WorkbenchButton({dismiss();open()}){Text(uiString(R.string.aide_show))}},
            dismissButton={WorkbenchButton({dismiss()}){Text(uiString(R.string.aide_later))}})
    }
}

@Composable internal fun UpdateSettings(){
    val ctx=LocalContext.current
    val prefs=remember(ctx){AppUpdates.store(ctx)}
    val scope=rememberCoroutineScope()
    var frequency by pref(prefs,"frequency","daily")
    var unmetered by pref(prefs,"unmetered","off")
    var skipped by pref(prefs,"skip","")
    val metadata by pref(prefs,"latest","")
    val release=remember(metadata){AppUpdates.cached(ctx)}
    var checked by remember {mutableLongStateOf(prefs.getLong("checked",0L))}
    var info by remember {mutableStateOf("")}
    var running by remember {mutableStateOf<Job?>(null)}
    var percent by remember {mutableIntStateOf(-1)}
    val busy=running!=null
    var pending by rememberSaveable {mutableStateOf<String?>(null)}
    fun install(uri:Uri){
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }catch(_:Exception){info=uiString(R.string.aide_install_error)}
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        val file=pending
        pending=null
        if(file!=null && ctx.packageManager.canRequestPackageInstalls())install(Uri.parse(file))
        else info=uiString(R.string.aide_install_error)
    }
    val choices=listOf("daily","weekly","off")
    val labels=listOf(uiString(R.string.aide_daily),uiString(R.string.aide_weekly),uiString(R.string.aide_manual))
    SettingsSection(uiString(R.string.pref_version)){
        SettingsChoice(uiString(R.string.aide_auto_check),labels,labels[choices.indexOf(frequency).coerceAtLeast(0)],
            uiString(R.string.aide_check_note)){frequency=choices[labels.indexOf(it)]}
        if(frequency!="off")SettingsSwitch(uiString(R.string.aide_unmetered),unmetered=="on"){
            unmetered=if(it)"on" else "off"
        }
        SettingsAction(uiString(R.string.aide_check_now),if(checked==0L)null else
            uiString(R.string.aide_checked,DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(checked))),!busy){
            running=scope.launch {
                try{
                    info=uiString(R.string.aide_checking)
                    val next=AppUpdates.check(ctx.applicationContext,true)
                    checked=prefs.getLong("checked",0L)
                    info=if(next==null)uiString(R.string.aide_about_current) else ""
                    if(next!=null)prefs.edit().putString("notified",next.version).apply()
                }catch(e:CancellationException){throw e}
                 catch(_:Exception){info=uiString(R.string.aide_check_error)}
                finally {running=null}
            }
        }
        if(info.isNotBlank())SettingsInfo("AIDE",info)
    }
    if(release!=null){
        SettingsSection(uiString(R.string.aide_new_version,release.version)){
            SettingsAction(if(percent<0)uiString(R.string.aide_download) else "$percent%",release.filename+" · "+
                "%.1f MiB".format(release.size/1048576.0),!busy){
                running=scope.launch {
                    try{
                        percent=0
                        info=""
                        val uri=AppUpdates.prepare(ctx.applicationContext,release){percent=(it*100).toInt()}
                        if(ctx.packageManager.canRequestPackageInstalls())install(uri)
                        else {
                            pending=uri.toString()
                            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+ctx.packageName)))
                        }
                    }catch(e:CancellationException){throw e}
                     catch(_:Exception){info=uiString(R.string.aide_download_error)}
                    finally {running=null;percent=-1}
                }
            }
            if(percent>=0)SettingsAction(uiString(R.string.pref_cancel)){running?.cancel()}
            SettingsSwitch(uiString(R.string.aide_skip),skipped==release.version){skipped=if(it)release.version else ""}
        }
    }
    SettingsCard {
        SettingsLink("book",uiString(R.string.aide_releases),"GitHub Releases"){ctx.browse("$aideRepo/releases")}
    }
}
