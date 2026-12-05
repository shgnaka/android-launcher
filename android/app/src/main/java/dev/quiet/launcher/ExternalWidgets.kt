package dev.quiet.launcher

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.quiet.core.DeviceInfoCore
import dev.quiet.core.LauncherException
import dev.quiet.core.WidgetRegistration
import kotlinx.coroutines.delay

internal class ExternalWidgets(
    private val activity: ComponentActivity,
    private val core: DeviceInfoCore,
) {
    private val manager = AppWidgetManager.getInstance(activity)
    private val host = AppWidgetHost(activity, 0x51554945)
    private val views = mutableMapOf<Int, AppWidgetHostView>()
    private var registrations = emptyList<WidgetRegistration>()
    private val pending = activity.getSharedPreferences("widget-activity-result", 0)

    var widgets by mutableStateOf<List<WidgetText>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private val bind = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val id = pending.getInt("id", -1)
        if (id >= 0 && pending.getString("phase", null) == "bind") {
            val resultId = result.data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1) ?: -1
            if (resultId >= 0 && resultId != id) return@registerForActivityResult
            if (result.resultCode == Activity.RESULT_OK && resultId == id) {
                configure(id)
            } else {
                discard(id)
            }
        }
    }

    fun start() {
        host.startListening()
        reload()
    }

    fun stop() = host.stopListening()

    fun cancelPending() {
        val id = pending.getInt("id", -1)
        if (id < 0) return
        if (registrations.any { it.id == id }) {
            pending.edit().clear().commit()
        } else {
            discard(id)
        }
        error = null
    }

    fun providers(): List<AppWidgetProviderInfo> =
        manager.installedProviders.sortedBy { label(it) }

    fun label(info: AppWidgetProviderInfo): String = info.loadLabel(activity.packageManager)

    fun add(info: AppWidgetProviderInfo) {
        if (pending.contains("id")) {
            error = "ウィジェットの設定が進行中です"
            return
        }
        val id = host.allocateAppWidgetId()
        if (!savePending(id, "bind")) {
            host.deleteAppWidgetId(id)
            return
        }
        try {
            if (manager.bindAppWidgetIdIfAllowed(id, info.provider)) {
                configure(id)
            } else {
                bind.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider))
            }
        } catch (_: ActivityNotFoundException) {
            discard(id)
            error = "ウィジェットの許可画面を開けません"
        } catch (_: SecurityException) {
            discard(id)
            error = "ウィジェットにアクセスできません"
        }
    }

    @Suppress("DEPRECATION")
    private fun configure(id: Int) {
        val info = manager.getAppWidgetInfo(id)
        if (info == null) {
            discard(id)
            error = "ウィジェットを連携できません"
        } else if (info.configure == null) {
            finish(id, info)
        } else if (savePending(id, "configure")) {
            try {
                host.startAppWidgetConfigureActivityForResult(activity, id, 0, configureRequest(id), null)
            } catch (_: ActivityNotFoundException) {
                discard(id)
                error = "ウィジェットの設定画面を開けません"
            } catch (_: SecurityException) {
                discard(id)
                error = "ウィジェットの設定画面を開けません"
            }
        } else {
            discard(id)
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (pending.getString("phase", null) != "configure") return
        val id = pending.getInt("id", -1)
        if (id < 0 || requestCode != configureRequest(id)) return
        val info = manager.getAppWidgetInfo(id)
        if (resultCode == Activity.RESULT_OK && resultMatches(id, data) && info != null) {
            finish(id, info)
        } else {
            discard(id)
        }
    }

    private fun resultMatches(id: Int, data: Intent?): Boolean =
        data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)?.let { it == id } ?: true

    private fun savePending(id: Int, phase: String): Boolean {
        val saved = pending.edit().putInt("id", id).putString("phase", phase).commit()
        if (!saved) error = "ウィジェットの操作を保存できません"
        return saved
    }

    private fun finish(id: Int, info: AppWidgetProviderInfo) {
        try {
            core.registerWidget(id, label(info))
            pending.edit().clear().commit()
            reload()
        } catch (_: LauncherException) {
            discard(id)
            error = "ウィジェットの登録を保存できません"
        }
    }

    private fun discard(id: Int) {
        val stillRegistered = try {
            core.widgets().any { it.id == id }
        } catch (_: LauncherException) {
            error = "ウィジェットの登録を確認できません"
            return
        }
        if (!stillRegistered) host.deleteAppWidgetId(id)
        pending.edit().clear().commit()
    }

    fun remove(id: Int) {
        try {
            core.removeWidget(id)
            if (pending.getInt("id", -1) == id) pending.edit().clear().commit()
            views.remove(id)
            host.deleteAppWidgetId(id)
            reload()
        } catch (_: LauncherException) {
            error = "ウィジェットの削除を保存できません"
        }
    }

    private fun reload() {
        registrations = try {
            core.widgets()
        } catch (_: LauncherException) {
            error = "ウィジェットの登録を読み込めません"
            emptyList()
        }
        refresh()
    }

    @Suppress("DEPRECATION")
    fun refresh() {
        views.keys.retainAll(registrations.map { it.id }.toSet())
        widgets = registrations.map { registration ->
            val info = manager.getAppWidgetInfo(registration.id)
            val title = info?.let(::label)?.takeIf(String::isNotBlank) ?: registration.name
            val summary = if (info == null) "未連携" else try {
                val view = views.getOrPut(registration.id) {
                    host.createView(activity, registration.id, info).also {
                        it.updateAppWidgetSize(null, 280, 120, 360, 240)
                    }
                }
                val width = View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY)
                val height = View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.AT_MOST)
                if (view.isLayoutRequested) {
                    view.measure(width, height)
                    view.layout(0, 0, 1024, view.measuredHeight)
                }
                widgetText(view, title) ?: "内容を表示できません"
            } catch (_: RuntimeException) {
                "内容を表示できません"
            }
            WidgetText(registration.id, title, summary)
        }
    }

    private fun widgetText(root: View, title: String): String? {
        val queue = ArrayDeque<View>()
        queue.add(root)
        val lines = linkedSetOf<String>()
        repeat(512) {
            val view = queue.removeFirstOrNull() ?: return lines.joinToString(" · ").takeIf(String::isNotBlank)
            if (view.visibility != View.VISIBLE) return@repeat
            val values = listOf((view as? TextView)?.text, view.contentDescription)
            values.mapNotNull { it?.toString()?.trim() }
                .filter { it.isNotEmpty() && it != title }
                .forEach { lines.add(it) }
            if (view is ViewGroup) {
                for (index in 0 until minOf(view.childCount, 512 - queue.size)) {
                    queue.add(view.getChildAt(index))
                }
            }
        }
        return lines.joinToString(" · ").takeIf(String::isNotBlank)
    }

    private fun configureRequest(id: Int): Int = 0x4000 + (id and 0x3fff)
}

internal data class WidgetText(val id: Int, val title: String, val summary: String)

@Composable
internal fun WidgetInformation(controller: ExternalWidgets, activity: ComponentActivity) {
    var providers by remember { mutableStateOf<List<AppWidgetProviderInfo>?>(null) }
    var removing by remember { mutableStateOf<WidgetText?>(null) }
    LaunchedEffect(controller, activity) {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                controller.refresh()
                delay(1_000)
            }
        }
    }
    for (widget in controller.widgets) {
        Text(widget.title)
        Text(widget.summary, maxLines = 1)
        TextButton(onClick = { removing = widget }) { Text("削除") }
    }
    controller.error?.let { Text(it) }
    if (controller.error == "ウィジェットの設定が進行中です") {
        TextButton(onClick = controller::cancelPending) { Text("保留中の操作を取り消す") }
    }
    TextButton(onClick = { providers = controller.providers() }) { Text("ウィジェットを追加") }
    providers?.let { choices ->
        AlertDialog(
            onDismissRequest = { providers = null },
            title = { Text("ウィジェットを選択") },
            text = {
                if (choices.isEmpty()) Text("利用できるウィジェットがありません")
                else LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(choices) { info ->
                        TextButton(onClick = {
                            providers = null
                            controller.add(info)
                        }) { Text(controller.label(info)) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { providers = null }) { Text("閉じる") } },
        )
    }
    removing?.let { widget ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(widget.title) },
            text = { Text("このウィジェットを削除しますか") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    controller.remove(widget.id)
                }) { Text("削除") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("キャンセル") } },
        )
    }
}
