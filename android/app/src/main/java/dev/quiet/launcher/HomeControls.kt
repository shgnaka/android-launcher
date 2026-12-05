package dev.quiet.launcher

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.quiet.core.HomeEdit
import dev.quiet.core.HomePreferences
import dev.quiet.core.LauncherApp

@Composable
internal fun HomeSettingsDialog(
    preferences: HomePreferences,
    favorites: List<LauncherApp>,
    onEdit: (HomeEdit) -> Unit,
    onClose: () -> Unit,
    error: String?,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("ホームの設定") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                HomeSwitch("ダークモード", preferences.dark) { onEdit(HomeEdit.SetDark(it)) }
                HomeSwitch("天気", preferences.showWeather) { onEdit(HomeEdit.ShowWeather(it)) }
                HomeSwitch("画面時間", preferences.showUsage) { onEdit(HomeEdit.ShowUsage(it)) }
                HomeSwitch("メディア", preferences.showMedia) { onEdit(HomeEdit.ShowMedia(it)) }
                Row {
                    TextButton(
                        enabled = preferences.fontPercent > 80u,
                        onClick = { onEdit(HomeEdit.SetFontPercent((preferences.fontPercent - 10u).toUShort())) },
                    ) { Text("文字を小さく") }
                    Text("${preferences.fontPercent}%")
                    TextButton(
                        enabled = preferences.fontPercent < 160u,
                        onClick = { onEdit(HomeEdit.SetFontPercent((preferences.fontPercent + 10u).toUShort())) },
                    ) { Text("文字を大きく") }
                }
                favorites.forEachIndexed { index, app ->
                    Row {
                        Text(app.label, Modifier.weight(1f), maxLines = 1)
                        TextButton(enabled = index > 0, onClick = {
                            onEdit(HomeEdit.MoveFavorite(app.component, -1))
                        }) { Text("上へ") }
                        TextButton(enabled = index < favorites.lastIndex, onClick = {
                            onEdit(HomeEdit.MoveFavorite(app.component, 1))
                        }) { Text("下へ") }
                        TextButton(onClick = { onEdit(HomeEdit.ToggleFavorite(app.component)) }) { Text("外す") }
                    }
                }
                error?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("閉じる") } },
    )
}

@Composable
private fun HomeSwitch(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row {
        Checkbox(checked = value, onCheckedChange = onChange)
        Text(label)
    }
}
