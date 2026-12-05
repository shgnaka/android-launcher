package dev.quiet.launcher

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.quiet.core.DeviceInfoCore
import dev.quiet.core.DevicePreferences
import dev.quiet.core.LauncherException
import dev.quiet.core.HomePreferences
import dev.quiet.core.WeatherSnapshot
import dev.quiet.core.ScreenTransition
import dev.quiet.core.ScreenTransitionEvent
import dev.quiet.core.aggregateScreenSeconds
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface ScreenTime {
    data object PermissionRequired : ScreenTime
    data object Unavailable : ScreenTime
    data class Available(val seconds: Long) : ScreenTime
}

@Suppress("DEPRECATION")
internal fun readScreenTime(context: Context, last24h: Boolean): ScreenTime {
    try {
        val appOps = context.getSystemService(AppOpsManager::class.java)
            ?: return ScreenTime.Unavailable
        if (appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(),
                context.packageName) != AppOpsManager.MODE_ALLOWED
        ) return ScreenTime.PermissionRequired

        val now = ZonedDateTime.now()
        val until = now.toInstant().toEpochMilli()
        val dayMillis = 86_400_000L
        val from = if (last24h) until - dayMillis else
            now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()
        val manager = context.getSystemService(UsageStatsManager::class.java)
            ?: return ScreenTime.Unavailable
        val events = manager.queryEvents(from - 7 * dayMillis, until)
            ?: return ScreenTime.Unavailable
        val event = UsageEvents.Event()
        val transitions = buildList {
            while (events.hasNextEvent() && events.getNextEvent(event)) {
                val transition = when (event.eventType) {
                    UsageEvents.Event.SCREEN_INTERACTIVE -> ScreenTransition.INTERACTIVE
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> ScreenTransition.NON_INTERACTIVE
                    UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP ->
                        ScreenTransition.RESET
                    else -> continue
                }
                add(ScreenTransitionEvent(transition, event.timeStamp))
            }
        }
        if (transitions.isEmpty()) return ScreenTime.Unavailable
        return ScreenTime.Available(aggregateScreenSeconds(transitions, from, until))
    } catch (_: SecurityException) {
        return ScreenTime.PermissionRequired
    }
}

@Composable
internal fun DeviceInformation(core: DeviceInfoCore, activity: ComponentActivity, home: HomePreferences?) {
    var preferences by remember { mutableStateOf<DevicePreferences?>(null) }
    var weather by remember { mutableStateOf<WeatherSnapshot?>(null) }
    var screenTime by remember { mutableStateOf<ScreenTime>(ScreenTime.Unavailable) }
    var coordinates by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(core, activity, revision, home) {
        activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val current = try {
                withContext(Dispatchers.IO) {
                    core.reloadWeather()
                    core.preferences()
                }
            } catch (_: LauncherException.SettingsUnreadable) {
                preferences = null
                weather = null
                error = "設定を読み込めません"
                return@repeatOnLifecycle
            }
            preferences = current
            if (!editing) coordinates = current.weatherLocation
            launch {
                while (true) {
                    weather = withContext(Dispatchers.IO) { core.weatherSnapshot() }
                    delay(1_000)
                }
            }
            if (current.showUsage) launch {
                while (true) {
                    screenTime = withContext(Dispatchers.IO) {
                        readScreenTime(activity, current.usageLast24h)
                    }
                    delay(30_000)
                }
            }
        }
    }

    fun save(update: () -> Unit, afterSave: () -> Unit = {}) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { update() }
                error = null
                afterSave()
                revision++
            } catch (failure: LauncherException) {
                error = when (failure) {
                    is LauncherException.InvalidWeatherLocation -> "緯度と経度を確認してください"
                    is LauncherException.SettingsUnreadable -> "設定を読み込めません"
                    is LauncherException.SettingsUnwritable -> "設定を保存できません"
                    is LauncherException.HomeDoesNotFit -> "ホームに収まりません"
                }
            } finally {
                saving = false
            }
        }
    }

    preferences?.let { current ->
        if (current.showWeather) weather?.text?.let { Text(it) }
        if (current.showMedia) MediaInformation(activity)
        weather?.error?.let { Text(it) }
        if (current.showUsage) {
            val period = if (current.usageLast24h) "直近24時間" else "今日"
            when (val usage = screenTime) {
                ScreenTime.PermissionRequired -> TextButton(onClick = {
                    try {
                        activity.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    } catch (_: ActivityNotFoundException) {
                        error = "使用状況へのアクセス設定を開けません"
                    }
                }) { Text("使用状況へのアクセスを許可") }
                ScreenTime.Unavailable -> Text("画面時間（$period） —")
                is ScreenTime.Available -> Text("画面時間（$period） ${usage.seconds / 3600}時間${usage.seconds / 60 % 60}分")
            }
            TextButton(
                enabled = !saving,
                onClick = {
                    save(update = { core.setUsagePeriod(!current.usageLast24h) },
                        afterSave = { screenTime = ScreenTime.Unavailable })
                },
            ) { Text(if (current.usageLast24h) "今日の画面時間に切り替え" else "直近24時間に切り替え") }
        }
        TextButton(onClick = { editing = true }) { Text("天気の地点を設定") }
        if (editing) {
            AlertDialog(
                onDismissRequest = {
                    if (!saving) {
                        editing = false
                        coordinates = current.weatherLocation
                    }
                },
                title = { Text("天気の地点") },
                text = {
                    Column {
                        OutlinedTextField(
                            value = coordinates,
                            onValueChange = { coordinates = it },
                            label = { Text("緯度,経度") },
                            enabled = !saving,
                            singleLine = true,
                        )
                        error?.let { Text(it) }
                    }
                },
                confirmButton = {
                    TextButton(enabled = !saving, onClick = {
                        val value = coordinates
                        save(update = { core.setWeatherLocation(value) }, afterSave = {
                            weather = null
                            editing = false
                        })
                    }) { Text("保存") }
                },
                dismissButton = {
                    TextButton(enabled = !saving, onClick = {
                        editing = false
                        coordinates = current.weatherLocation
                        error = null
                    }) { Text("キャンセル") }
                },
            )
        }
    }
    if (!editing) error?.let { Text(it) }
}
