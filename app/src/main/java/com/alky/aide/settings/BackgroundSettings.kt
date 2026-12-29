package com.alky.aide

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val backgroundPage = "后台运行"
internal const val backgroundFlowsRoute = "background.workflows"

private data class BackgroundAccess(
    val notifications:Boolean?, val result:Int?, val progress:Int?, val overlay:Boolean?,
    val restricted:Boolean?, val exempt:Boolean?, val saver:Boolean?, val dataRestriction:Int?
) {
    val canNotify get() = notifications == true && result != NotificationManager.IMPORTANCE_NONE
}

private fun Context.backgroundAccess():BackgroundAccess {
    val manager = getSystemService(NotificationManager::class.java)
    val power = getSystemService(PowerManager::class.java)
    runCatching { TaskAlerts.ensureChannels(this) }
    fun channel(id:String) = runCatching { manager.getNotificationChannel(id)?.importance }.getOrNull()
    return BackgroundAccess(
        runCatching { manager.areNotificationsEnabled() }.getOrNull(),
        channel(TaskAlerts.resultChannel), channel(TaskAlerts.progressChannel),
        runCatching { Settings.canDrawOverlays(this) }.getOrNull(),
        runCatching { getSystemService(ActivityManager::class.java).isBackgroundRestricted }.getOrNull(),
        runCatching { power.isIgnoringBatteryOptimizations(packageName) }.getOrNull(),
        runCatching { power.isPowerSaveMode }.getOrNull(),
        runCatching { getSystemService(ConnectivityManager::class.java).restrictBackgroundStatus }.getOrNull()
    )
}

private fun channelSummary(importance:Int?, description:String):String {
    val state = when (importance) {
        null -> "查看系统设置"
        NotificationManager.IMPORTANCE_NONE -> "已关闭"
        NotificationManager.IMPORTANCE_MIN, NotificationManager.IMPORTANCE_LOW -> "低重要性"
        else -> "已开启"
    }
    return "$state · $description"
}

private fun FlowAlarms.Status.summary():String {
    if (registered == 0) return "当前项目暂无定时任务"
    val next = when {
        scheduled < registered -> "${registered - scheduled} 项未登记，请检查定时设置"
        nextDue == null -> "等待本轮结束"
        nextDue <= System.currentTimeMillis() -> "已到计划时间，等待系统调度"
        else -> "下次计划 " + Instant.ofEpochMilli(nextDue).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("M 月 d 日 HH:mm"))
    }
    return "当前项目已登记 $scheduled 项 · $next"
}

@Composable internal fun BackgroundSettings(settings:SharedPreferences, project:String, workflows:()->Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val uri = Uri.fromParts("package", ctx.packageName, null)
    var alerts by pref(settings, "taskAlerts", "开")
    var overlay by remember(settings) { mutableStateOf(settings.getBoolean("taskOverlay", false)) }
    var queue by remember(settings) { mutableStateOf(settings.getBoolean("backgroundQueue", false)) }
    var access by remember { mutableStateOf<BackgroundAccess?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var scheduleRefresh by remember { mutableIntStateOf(0) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    fun setOverlay(value:Boolean) {
        overlay = value
        settings.edit().putBoolean("taskOverlay", value).apply()
    }
    LifecycleResumeEffect(ctx, project) {
        val unsubscribe = FlowAlarms.observe(app, project) { scheduleRefresh++ }
        refresh++
        onPauseOrDispose { unsubscribe() }
    }
    LaunchedEffect(refresh, app) {
        val current = withContext(Dispatchers.IO) { app.backgroundAccess() }
        access = current
        overlay = settings.getBoolean("taskOverlay", false)
        queue = settings.getBoolean("backgroundQueue", false)
        // A visit to a permission detail row alone never opts the user into a feature.
        if (pending == "overlay" && current.overlay == true) setOverlay(true)
        if (pending == "alerts" && current.canNotify) alerts = "开"
        pending = null
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        alerts = if (granted) "开" else "关"
        refresh++
    }
    fun open(vararg intents:Intent) {
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
        for (intent in listOf(*intents, details, Intent(Settings.ACTION_SETTINGS))) {
            if (runCatching { ctx.startActivity(intent) }.isSuccess) return
        }
        pending = null
        Toast.makeText(ctx, "请在系统设置中打开 AIDE 的应用详情", Toast.LENGTH_SHORT).show()
    }
    fun notificationSettings(channel:String? = null) {
        val general = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        if (channel == null) open(general)
        else open(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channel), general)
    }
    fun overlaySettings() = open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri),
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))

    val state = access
    SettingsSection("任务通知") {
        SettingsSwitch("任务与确认通知", alerts == "开" && state?.canNotify == true, enabled=state != null,
            summary=when {
                state?.notifications == false -> "系统通知未授权，开启后可接收任务提醒"
                state?.result == NotificationManager.IMPORTANCE_NONE -> "任务与确认渠道已关闭，点按前往系统设置"
                else -> "完成、失败或需要确认时提醒。通知隐藏对话和代码。"
            }) { on ->
            when {
                !on -> alerts = "关"
                state?.canNotify == true -> alerts = "开"
                Build.VERSION.SDK_INT >= 33 && !settings.getBoolean("askedTaskAlerts", false) &&
                    ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED -> {
                    settings.edit().putBoolean("askedTaskAlerts", true).apply()
                    runCatching { request.launch(Manifest.permission.POST_NOTIFICATIONS) }.onFailure {
                        pending = "alerts"
                        notificationSettings()
                    }
                }
                else -> {
                    pending = "alerts"
                    notificationSettings(TaskAlerts.resultChannel.takeIf { state?.notifications == true })
                }
            }
        }
        SettingsLink("settings", "系统通知权限", when (state?.notifications) {
            true -> "已允许"
            false -> "未允许"
            null -> "查看系统设置"
        }) { notificationSettings() }
        SettingsLink("play", "正在执行", if(state?.notifications==false)"需要系统通知权限" else channelSummary(state?.progress, "任务进度与停止")) {
            notificationSettings(TaskAlerts.progressChannel)
        }
        SettingsLink("chat", "任务与确认", if(state?.notifications==false)"需要系统通知权限" else channelSummary(state?.result, "完成与审批提醒")) {
            notificationSettings(TaskAlerts.resultChannel)
        }
    }
    SettingsSection("后台任务") {
        SettingsSwitch("后台续发队列", queue,
            summary="离开后继续发送本对话的纯文本队列。附件和确认需返回前台。") { on ->
            queue = on
            settings.edit().putBoolean("backgroundQueue", on).apply()
        }
        SettingsSwitch("任务悬浮窗", overlay && state?.overlay == true, enabled=state != null,
            summary="轻点返回对话，可拖动、隐藏或停止任务。") { on ->
            if (!on || state?.overlay == true) setOverlay(on)
            else {
                pending = "overlay"
                overlaySettings()
            }
        }
        SettingsLink("tiles", "显示在其他应用上层", when (state?.overlay) {
            true -> "已允许"
            false -> "未允许，请在系统列表中选择 AIDE"
            null -> "查看系统设置"
        }) { overlaySettings() }
    }
    SettingsSection("系统限制") {
        SettingsLink("device", "后台限制与应用详情", when (state?.restricted) {
            true -> "后台活动受限，请检查 AIDE 的电量用法"
            false -> "系统未限制后台活动"
            null -> "检查后台活动权限"
        }) { open() }
        SettingsLink("cloud", "后台数据", when (state?.dataRestriction) {
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> "流量节省模式限制了后台联网"
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> "流量节省模式下仍可使用后台数据"
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED -> "流量节省模式未开启"
            else -> "查看系统流量限制"
        }) { open(Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, uri)) }
        SettingsLink("moon", "电池优化", when (state?.exempt) {
            true -> "AIDE 已设为不优化"
            false -> "系统正在优化 AIDE，锁屏后长任务可能延迟"
            null -> "在系统列表中查看 AIDE"
        }) { open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        if (state?.saver == true) SettingsLink("sun", "省电模式", "已开启，可能延迟后台任务") {
            open(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
        }
        val xiaomi = Build.MANUFACTURER.equals("Xiaomi", true) || Build.BRAND.lowercase() in setOf("xiaomi", "redmi", "poco")
        SettingsInfo(if (xiaomi) "小米后台自启动" else "后台运行提示",
            (if (xiaomi) "在系统设置中搜索「后台自启动」，为 AIDE 开启。" else "") +
                "省电策略和系统限制仍可能中断任务，无法保证常驻。")
    }
    val running = FlowRuns.live?.takeIf { it.project == project && it.timed }
    var status by remember(project) { mutableStateOf("正在检查系统调度") }
    LaunchedEffect(project, refresh, scheduleRefresh, running) {
        status = withContext(Dispatchers.IO) {
            runCatching { FlowAlarms.status(app, project).summary() }.getOrDefault("暂时无法读取系统调度")
        }
    }
    SettingsSection("定时工作流") {
        SettingsLink("workflow", "管理工作流", running?.let { "正在运行 · ${it.detail}" } ?: status, open=workflows)
        SettingsInfo("定时执行", "触发时间以系统调度为准。工具沿用当前审批规则。")
    }
}
