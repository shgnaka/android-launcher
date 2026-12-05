package dev.quiet.launcher

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.quiet.core.DeviceInfoCore
import dev.quiet.core.LauncherApp
import dev.quiet.core.LauncherCore
import dev.quiet.core.LauncherException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var deviceInfo: DeviceInfoCore
    private lateinit var externalWidgets: ExternalWidgets
    private var core by mutableStateOf<LauncherCore?>(null)
    private var drawerOpen by mutableStateOf(false)
    private var query by mutableStateOf("")
    private var status by mutableStateOf<String?>(null)
    private var refresh: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deviceInfo = DeviceInfoCore(filesDir.resolve("settings.json").path)
        externalWidgets = ExternalWidgets(this, deviceInfo)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    LauncherScreen(
                        drawerOpen = drawerOpen,
                        query = query,
                        core = core,
                        status = status,
                        deviceInformation = {
                            DeviceInformation(deviceInfo, this)
                            WidgetInformation(externalWidgets, this)
                        },
                        onOpen = ::openDrawer,
                        onClose = ::returnHome,
                        onQuery = { query = it },
                        onLaunch = ::launchApp,
                        onRequestHome = ::requestHome,
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        externalWidgets.start()
    }

    override fun onStop() {
        externalWidgets.stop()
        super.onStop()
    }

    @Deprecated("Routes AppWidgetHost configuration results")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        externalWidgets.onActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
        super.onResume()
        refresh?.cancel()
        refresh = lifecycleScope.launch {
            try {
                val apps = withContext(Dispatchers.IO) { loadApps() }
                val next = LauncherCore(filesDir.resolve("settings.json").path, apps)
                val previous = core
                core = next
                previous?.destroy()
                status = null
            } catch (_: LauncherException.SettingsUnreadable) {
                clearCore()
                status = "設定を読み込めません"
            } catch (_: SecurityException) {
                clearCore()
                status = "アプリ一覧を取得できません"
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) returnHome()
    }

    override fun onDestroy() {
        refresh?.cancel()
        clearCore()
        super.onDestroy()
        deviceInfo.destroy()
    }

    @Suppress("DEPRECATION")
    private fun loadApps(): List<LauncherApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(intent, 0)
            .mapNotNull { result ->
                val activity = result.activityInfo
                if (activity.packageName == packageName || activity.packageName == "dev.quiet.launcher") {
                    return@mapNotNull null
                }
                LauncherApp(
                    component = ComponentName(activity.packageName, activity.name).flattenToString(),
                    label = result.loadLabel(packageManager).toString(),
                )
            }
    }

    private fun clearCore() {
        val previous = core
        core = null
        previous?.destroy()
    }

    private fun openDrawer() {
        drawerOpen = true
    }

    private fun returnHome() {
        drawerOpen = false
        query = ""
    }

    private fun launchApp(component: String) {
        val target = core?.launchTarget(component)?.let(ComponentName::unflattenFromString) ?: return
        try {
            startActivity(Intent.makeMainActivity(target))
        } catch (_: ActivityNotFoundException) {
            status = "アプリを起動できません"
        } catch (_: SecurityException) {
            status = "アプリを起動できません"
        }
    }

    private fun requestHome() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val roles = getSystemService(RoleManager::class.java)
                if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME) &&
                    !roles.isRoleHeld(RoleManager.ROLE_HOME)
                ) {
                    startActivity(roles.createRequestRoleIntent(RoleManager.ROLE_HOME))
                    return
                }
            }
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            status = "標準ホームの設定を開けません"
        } catch (_: SecurityException) {
            status = "標準ホームの設定を開けません"
        }
    }
}

@Composable
private fun LauncherScreen(
    drawerOpen: Boolean,
    query: String,
    core: LauncherCore?,
    status: String?,
    deviceInformation: @Composable () -> Unit,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    onQuery: (String) -> Unit,
    onLaunch: (String) -> Unit,
    onRequestHome: () -> Unit,
) {
    BackHandler(enabled = drawerOpen, onBack = onClose)
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp),
    ) {
        if (!drawerOpen) {
            Column(
                Modifier.fillMaxSize().pointerInput(onOpen) {
                    var distance = 0f
                    detectVerticalDragGestures(
                        onDragStart = { distance = 0f },
                        onDragEnd = { if (distance <= -48.dp.toPx()) onOpen() },
                    ) { change, amount ->
                        change.consume()
                        distance += amount
                    }
                },
            ) {
                TextButton(onClick = onOpen) { Text("アプリ一覧を開く") }
                TextButton(onClick = onRequestHome) { Text("標準のホームアプリに設定") }
                status?.let { Text(it) }
                Column(Modifier.verticalScroll(rememberScrollState())) { deviceInformation() }
            }
        } else {
            AppDrawer(core, query, status, onQuery, onLaunch)
        }
    }
}

@Composable
private fun AppDrawer(
    core: LauncherCore?,
    query: String,
    status: String?,
    onQuery: (String) -> Unit,
    onLaunch: (String) -> Unit,
) {
    val results = remember(core, query) { core?.search(query).orEmpty() }
    val listState = rememberLazyListState()
    LaunchedEffect(query) { listState.scrollToItem(0) }

    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        label = { Text("アプリを検索") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier.fillMaxWidth(),
    )
    when {
        status != null -> Text(status)
        core == null -> Text("アプリ一覧を読み込み中")
        results.isEmpty() -> Text("0 件")
    }
    LazyColumn(state = listState) {
        items(results, key = { it.component }) { app ->
            Text(
                text = app.label,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onLaunch(app.component) }
                    .padding(vertical = 12.dp),
            )
        }
    }
}
