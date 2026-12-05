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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.quiet.core.DeviceInfoCore
import dev.quiet.core.HomeEdit
import dev.quiet.core.HomePreferences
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
    private var home by mutableStateOf<HomePreferences?>(null)
    private var homeSettingsOpen by mutableStateOf(false)
    private var homeError by mutableStateOf<String?>(null)
    private var savingHome = false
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
            val preferences = home
            val density = LocalDensity.current
            val scale = (preferences?.fontPercent?.toInt() ?: 100) / 100f
            MaterialTheme(colorScheme = if (preferences?.dark == true) darkColorScheme() else lightColorScheme()) {
                CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * scale)) {
                    Surface(Modifier.fillMaxSize()) {
                        LauncherScreen(
                            drawerOpen = drawerOpen,
                            query = query,
                            core = core,
                            status = status,
                            preferences = preferences,
                            settingsOpen = homeSettingsOpen,
                            homeError = homeError,
                            onSettings = { open ->
                                homeError = null
                                homeSettingsOpen = open
                            },
                            onHomeEdit = ::editHome,
                            deviceInformation = {
                                DeviceInformation(deviceInfo, this, preferences)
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
                val (apps, currentHome) = withContext(Dispatchers.IO) {
                    loadApps() to deviceInfo.homePreferences()
                }
                val next = LauncherCore(filesDir.resolve("settings.json").path, apps)
                val previous = core
                core = next
                home = currentHome
                previous?.destroy()
                status = null
            } catch (_: LauncherException.SettingsUnreadable) {
                clearCore()
                home = null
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
        homeSettingsOpen = false
        query = ""
    }

    private fun editHome(edit: HomeEdit, height: Float, installed: List<String>) {
        if (savingHome) return
        savingHome = true
        lifecycleScope.launch {
            try {
                home = withContext(Dispatchers.IO) {
                    deviceInfo.editHome(edit, height, installed)
                    deviceInfo.homePreferences()
                }
                homeError = null
            } catch (_: LauncherException.HomeDoesNotFit) {
                homeError = "ホームに収まりません"
            } catch (_: LauncherException) {
                homeError = "ホームの設定を保存できません"
            } finally {
                savingHome = false
            }
        }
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
    preferences: HomePreferences?,
    settingsOpen: Boolean,
    homeError: String?,
    onSettings: (Boolean) -> Unit,
    onHomeEdit: (HomeEdit, Float, List<String>) -> Unit,
    deviceInformation: @Composable () -> Unit,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    onQuery: (String) -> Unit,
    onLaunch: (String) -> Unit,
    onRequestHome: () -> Unit,
) {
    BackHandler(enabled = drawerOpen, onBack = onClose)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            .padding(horizontal = 16.dp),
    ) {
        val installed = remember(core) { core?.search("").orEmpty().associateBy { it.component } }
        val favorites = preferences?.favorites.orEmpty().mapNotNull(installed::get)
        val height = maxHeight.value
        val edit: (HomeEdit) -> Unit = { onHomeEdit(it, height, installed.keys.toList()) }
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
                TextButton(enabled = preferences != null, onClick = { onSettings(true) }) { Text("設定") }
                status?.let { Text(it) }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    favorites.forEach { app ->
                        TextButton(onClick = { onLaunch(app.component) }) { Text(app.label, maxLines = 1) }
                    }
                    deviceInformation()
                }
                if (settingsOpen && preferences != null) {
                    HomeSettingsDialog(preferences, favorites, edit, { onSettings(false) }, homeError)
                }
            }
        } else {
            Column(Modifier.imePadding()) {
                AppDrawer(core, query, homeError ?: status, onQuery, onLaunch,
                    preferences?.favorites.orEmpty().toSet()) { edit(HomeEdit.ToggleFavorite(it)) }
            }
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
    favorites: Set<String>,
    onToggleFavorite: (String) -> Unit,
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
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = app.label,
                    modifier = Modifier.weight(1f)
                        .heightIn(min = 48.dp)
                        .clickable { onLaunch(app.component) }
                        .padding(vertical = 12.dp),
                )
                TextButton(onClick = { onToggleFavorite(app.component) }) {
                    Text(if (app.component in favorites) "外す" else "登録")
                }
            }
        }
    }
}
