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
        null -> uiString(R.string.pref_open_system_settings)
        NotificationManager.IMPORTANCE_NONE -> uiString(R.string.pref_off)
        NotificationManager.IMPORTANCE_MIN, NotificationManager.IMPORTANCE_LOW -> uiString(R.string.pref_low_priority)
        else -> uiString(R.string.pref_on)
    }
    return "$state · $description"
}

private fun FlowAlarms.Status.summary():String {
    if (registered == 0) return if (waitingForEvent > 0) uiString(R.string.pref_waiting_for_events, waitingForEvent) else uiString(R.string.pref_no_automatic_tasks)
    val next = when {
        scheduled < registered -> uiString(R.string.pref_not_scheduled_check_triggers, registered - scheduled)
        nextDue == null -> uiString(R.string.pref_waiting_for_the_current_turn)
        nextDue <= System.currentTimeMillis() -> uiString(R.string.pref_due_waiting_for_android)
        else -> uiString(R.string.pref_next_run) + Instant.ofEpochMilli(nextDue).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern(uiString(R.string.pref_mmm_d_hh_mm)))
    }
    val signals = if (waitingForEvent > 0) uiString(R.string.pref_waiting_for_events_12, waitingForEvent) else ""
    return uiString(R.string.pref_scheduled, scheduled, signals, next)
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
        Toast.makeText(ctx, uiString(R.string.pref_open_aide_in_system_settings), Toast.LENGTH_SHORT).show()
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
    SettingsSection(uiString(R.string.pref_task_notifications)) {
        SettingsSwitch(uiString(R.string.pref_tasks_and_approvals), alerts == "开" && state?.canNotify == true, enabled=state != null,
            summary=when {
                state?.notifications == false -> uiString(R.string.pref_allow_notifications_to_receive_task_alerts)
                state?.result == NotificationManager.IMPORTANCE_NONE -> uiString(R.string.pref_task_alerts_are_off_open_system)
                else -> uiString(R.string.pref_get_alerts_for_completion_failure_or)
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
        SettingsLink("settings", uiString(R.string.pref_notification_permission), when (state?.notifications) {
            true -> uiString(R.string.pref_allowed)
            false -> uiString(R.string.pref_not_allowed)
            null -> uiString(R.string.pref_open_system_settings)
        }) { notificationSettings() }
        SettingsLink("play", uiString(R.string.pref_running), if(state?.notifications==false)uiString(R.string.pref_notification_permission_required) else channelSummary(state?.progress, uiString(R.string.pref_task_progress_and_stop_control))) {
            notificationSettings(TaskAlerts.progressChannel)
        }
        SettingsLink("chat", uiString(R.string.pref_tasks_and_approvals_28), if(state?.notifications==false)uiString(R.string.pref_notification_permission_required) else channelSummary(state?.result, uiString(R.string.pref_completion_and_approval_alerts))) {
            notificationSettings(TaskAlerts.resultChannel)
        }
    }
    SettingsSection(uiString(R.string.pref_background_tasks)) {
        SettingsSwitch(uiString(R.string.pref_continue_queued_messages), queue,
            summary=uiString(R.string.pref_send_queued_text_in_this_chat)) { on ->
            queue = on
            settings.edit().putBoolean("backgroundQueue", on).apply()
        }
        SettingsSwitch(uiString(R.string.pref_task_overlay), overlay && state?.overlay == true, enabled=state != null,
            summary=uiString(R.string.pref_tap_to_return_drag_to_move)) { on ->
            if (!on || state?.overlay == true) setOverlay(on)
            else {
                pending = "overlay"
                overlaySettings()
            }
        }
        SettingsLink("tiles", uiString(R.string.pref_display_over_other_apps), when (state?.overlay) {
            true -> uiString(R.string.pref_allowed)
            false -> uiString(R.string.pref_select_aide_in_the_system_list)
            null -> uiString(R.string.pref_open_system_settings)
        }) { overlaySettings() }
    }
    SettingsSection(uiString(R.string.pref_system_restrictions)) {
        SettingsLink("device", uiString(R.string.pref_background_access_and_app_info), when (state?.restricted) {
            true -> uiString(R.string.pref_restricted_check_battery_usage_for_aide)
            false -> uiString(R.string.pref_background_activity_is_unrestricted)
            null -> uiString(R.string.pref_check_background_access)
        }) { open() }
        SettingsLink("cloud", uiString(R.string.pref_background_data), when (state?.dataRestriction) {
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> uiString(R.string.pref_data_saver_limits_background_access)
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> uiString(R.string.pref_background_access_allowed_with_data_saver)
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED -> uiString(R.string.pref_data_saver_is_off)
            else -> uiString(R.string.pref_check_system_data_limits)
        }) { open(Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, uri)) }
        SettingsLink("moon", uiString(R.string.pref_battery_optimization), when (state?.exempt) {
            true -> uiString(R.string.pref_optimization_off_for_aide)
            false -> uiString(R.string.pref_optimization_may_delay_tasks_when_locked)
            null -> uiString(R.string.pref_find_aide_in_the_system_list)
        }) { open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        if (state?.saver == true) SettingsLink("sun", uiString(R.string.pref_battery_saver), uiString(R.string.pref_on_may_delay_tasks)) {
            open(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
        }
        val xiaomi = Build.MANUFACTURER.equals("Xiaomi", true) || Build.BRAND.lowercase() in setOf("xiaomi", "redmi", "poco")
        SettingsInfo(if (xiaomi) uiString(R.string.pref_xiaomi_autostart) else uiString(R.string.pref_background_activity_54),
            (if (xiaomi) uiString(R.string.pref_search_for_autostart_in_system_settings) else "") +
                uiString(R.string.pref_system_or_battery_restrictions_can_still))
    }
    val running = FlowRuns.live?.takeIf { it.project == project && it.timed }
    var status by remember(project) { mutableStateOf(uiString(R.string.pref_checking_schedule)) }
    LaunchedEffect(project, refresh, scheduleRefresh, running) {
        status = withContext(Dispatchers.IO) {
            runCatching { FlowAlarms.status(app, project).summary() }.getOrDefault(uiString(R.string.pref_schedule_unavailable))
        }
    }
    SettingsSection(uiString(R.string.pref_automated_workflows)) {
        SettingsLink("workflow", uiString(R.string.pref_manage_workflows), running?.let { uiString(R.string.pref_running_61, it.detail) } ?: status, open=workflows)
        SettingsInfo(uiString(R.string.pref_automation), uiString(R.string.pref_android_schedules_triggers_tool_approvals_still))
    }
}
