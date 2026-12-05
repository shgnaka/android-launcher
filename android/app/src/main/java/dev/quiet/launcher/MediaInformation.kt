package dev.quiet.launcher

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class MediaAccessService : NotificationListenerService()

private data class Session(
    val token: MediaSession.Token,
    val title: String,
    val actions: Long,
    val playing: Boolean,
)

private fun Context.mediaListener() = ComponentName(this, MediaAccessService::class.java)

private fun Context.allowedControllers(): List<MediaController> {
    val listener = mediaListener()
    val notifications = getSystemService(NotificationManager::class.java) ?: return emptyList()
    if (!notifications.isNotificationListenerAccessGranted(listener)) return emptyList()
    return getSystemService(MediaSessionManager::class.java)?.getActiveSessions(listener).orEmpty()
}

private fun readSessions(context: Context): List<Session> = try {
    context.allowedControllers().mapNotNull { controller ->
        val state = controller.playbackState ?: return@mapNotNull null
        val supported = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (state.actions and supported == 0L) return@mapNotNull null
        val label = try {
            val info = context.packageManager.getApplicationInfo(controller.packageName, 0)
            context.packageManager.getApplicationLabel(info).toString()
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            controller.packageName
        }
        Session(
            controller.sessionToken,
            controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?.takeIf(String::isNotBlank)?.let { "$label · $it" } ?: label,
            state.actions,
            state.isPlaying(),
        )
    }
} catch (_: SecurityException) {
    emptyList()
}

private fun PlaybackState.isPlaying(): Boolean =
    state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING ||
        state == PlaybackState.STATE_CONNECTING

private enum class MediaCommand { PREVIOUS, PLAY_PAUSE, NEXT }

private fun sendMediaCommand(context: Context, token: MediaSession.Token, command: MediaCommand) {
    try {
        val controller = context.allowedControllers().firstOrNull { it.sessionToken == token } ?: return
        val state = controller.playbackState ?: return
        val supported = when (command) {
            MediaCommand.PREVIOUS -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
            MediaCommand.NEXT -> PlaybackState.ACTION_SKIP_TO_NEXT
            MediaCommand.PLAY_PAUSE -> PlaybackState.ACTION_PLAY_PAUSE or
                if (state.isPlaying()) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
        }
        if (state.actions and supported == 0L) return
        when (command) {
            MediaCommand.PREVIOUS -> controller.transportControls.skipToPrevious()
            MediaCommand.NEXT -> controller.transportControls.skipToNext()
            MediaCommand.PLAY_PAUSE -> {
                if (state.isPlaying()) controller.transportControls.pause()
                else controller.transportControls.play()
            }
        }
    } catch (_: SecurityException) {
        // The user can revoke notification access between refresh and interaction.
    }
}

@Composable
internal fun MediaInformation(activity: ComponentActivity) {
    var sessions by remember { mutableStateOf(emptyList<Session>()) }
    var selected by remember { mutableStateOf<MediaSession.Token?>(null) }
    var denied by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(activity) {
        activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val manager = activity.getSystemService(NotificationManager::class.java)
                denied = manager?.isNotificationListenerAccessGranted(activity.mediaListener()) != true
                sessions = if (denied) emptyList() else withContext(Dispatchers.IO) {
                    readSessions(activity)
                }
                delay(1_000)
            }
        }
    }
    if (denied) TextButton(onClick = {
        try {
            activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            error = "通知アクセスの設定を開けません"
        }
    }) { Text("メディア操作の通知アクセスを許可") }
    error?.let { Text(it) }
    val session = sessions.firstOrNull { it.token == selected } ?: sessions.firstOrNull() ?: return
    Text(session.title, maxLines = 1)
    Row {
        TextButton(
            enabled = session.actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
            onClick = { sendMediaCommand(activity, session.token, MediaCommand.PREVIOUS) },
        ) { Text("前の曲") }
        val toggle = PlaybackState.ACTION_PLAY_PAUSE or
            if (session.playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
        TextButton(
            enabled = session.actions and toggle != 0L,
            onClick = { sendMediaCommand(activity, session.token, MediaCommand.PLAY_PAUSE) },
        ) { Text(if (session.playing) "一時停止" else "再生") }
        TextButton(
            enabled = session.actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
            onClick = { sendMediaCommand(activity, session.token, MediaCommand.NEXT) },
        ) { Text("次の曲") }
    }
    if (sessions.size > 1) TextButton(onClick = {
        selected = sessions[(sessions.indexOf(session) + 1) % sessions.size].token
    }) { Text("操作するセッションを切り替え") }
}
