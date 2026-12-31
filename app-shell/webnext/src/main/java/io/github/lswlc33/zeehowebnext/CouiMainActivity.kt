package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.StartupTiming.Stage
import io.github.lswlc33.zeehocoui.ui.LocalStartupTiming
import io.github.lswlc33.zeehocoui.ui.LocalHistoryHostPort
import io.github.lswlc33.zeehocoui.ui.LocalRidePosterShare
import io.github.lswlc33.zeehocoui.ui.RidePosterShare
import io.github.lswlc33.zeehocoui.ui.ZeehoCouiApp
import kotlinx.coroutines.*

/** Lifecycle, permissions, intents and native services only; all screens live in commonMain. */
class CouiMainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.withCouiAppLocale())

    private lateinit var runtime: AndroidKmpRuntime
    private lateinit var nativeBridge: AndroidKmpNativeBridge
    private lateinit var archiveBridge: AndroidSystemArchiveBridge
    private lateinit var systemHost: AndroidSystemHostPort
    private lateinit var intents: AndroidKmpIntentBridge
    private var pendingHost by mutableStateOf<PendingHostRequest?>(null)
    private var canGoBack by mutableStateOf(false)
    private var sharedBack: () -> Unit = {}
    private var foregroundRefresh: Job? = null
    private var foregroundRoute = ""

    override fun onStart() {
        super.onStart()
        AppState.foreground = true
        CouiSystemPaletteStore.invalidate()
    }

    override fun onStop() {
        AppState.foreground = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val diagnostics = BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "profile"
        val startup = if (diagnostics && savedInstanceState == null) StartupReport() else null
        super.onCreate(savedInstanceState)
        DialogCoordinator.bindNative(this)
        nativeBridge = AndroidKmpNativeBridge(this)
        archiveBridge = AndroidSystemArchiveBridge(this, nativeBridge)
        val store = AndroidSecureAppStore(this, storageBridge = archiveBridge)
        // SAF callbacks are registered in CREATED, before the first composition can resume.
        runtime = AndroidKmpRuntime(this, secureStore = store)
        // Overlap the one restore/refresh with host and Compose setup. The UI awaits this same
        // lifecycle-owned child so first-request completion still includes every secondary read.
        val initialRefresh = lifecycleScope.async(Dispatchers.Default) {
            if (startup == null) runtime.repository.loadAndRefresh() else try {
                withContext(startup) { runtime.repository.loadAndRefresh() }
            } finally {
                startup.mark(Stage.REFRESH_END)
            }
        }
        if (startup != null) lifecycleScope.launch(Dispatchers.Default) {
            initialRefresh.join()
            val responses = runtime.repository.state.value.responses
            val complete = responses["vehicle_home"]?.live == true && responses["battery_info"]?.live == true
            val report = startup.finish((application as? CouiApp)?.appInitNs ?: 0L, complete)
            AppLog.event(applicationContext, "lifecycle", "启动耗时", "startup", "info", report)
        }
        systemHost = AndroidSystemHostPort(this, runtime.repository, store, archiveBridge)
        intents = AndroidKmpIntentBridge(this)
        if (savedInstanceState == null) accept(intent)
        nativeBridge.bind(runtime.repository, lifecycleScope)
        AndroidKmpStatusFeed(this, runtime.repository).bind(lifecycleScope)
        foregroundRefresh = lifecycleScope.launch {
            var firstResume = true
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // The launch request covers the first resume. Later resumes still poll immediately.
                while (isActive) {
                    val snapshot = runtime.repository.state.value
                    if (!firstResume && initialRefresh.isCompleted && !snapshot.accountsLoaded && !snapshot.busy &&
                        snapshot.error.startsWith("STORAGE_READ")) {
                        try { withContext(Dispatchers.Default) { runtime.repository.loadAndRefresh() } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Keep current error state until next resume or explicit retry. */ }
                    } else if (!firstResume && initialRefresh.isCompleted && foregroundRoute !in setOf("big_map", "location") &&
                        snapshot.accountsLoaded && snapshot.account != null) {
                        try { withContext(Dispatchers.Default) { runtime.repository.refreshForeground() } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Silent polling keeps existing UI state; explicit refresh exposes retry feedback. */ }
                    }
                    firstResume = false
                    if (!isActive) break
                    delay(30_000)
                }
            }
        }
        setContent {
            val device = rememberAndroidDeviceHostPort(runtime.repository)
            val media = rememberAndroidMediaHostPort(runtime.repository)
            val projection = remember(media) { MediaProjectionHostAdapter(media, NoIosCarPlayBridge) }
            val currentMedia = rememberAndroidCurrentMediaHostPort()
            val mall = rememberAndroidMallHostPort()
            val profile = rememberAndroidProfileHostPort(runtime.repository)
            val phoneLogin = remember(runtime.repository) { AndroidPhoneLoginHostPort(this, runtime.repository) }
            val vehicleSettings = rememberAndroidVehicleSettingsPlatformPort(runtime.repository)
            val history = remember(runtime.repository) { AndroidHistoryHostPort(this, runtime.repository) }
            val request = pendingHost
            var ready by remember(request?.id) { mutableStateOf<PendingHostRequest?>(null) }
            LaunchedEffect(request?.id) {
                if (request == null) return@LaunchedEffect
                val resolved = try { intents.resolve(request, runtime.repository) }
                catch (_: AppFailure) { null }
                if (pendingHost?.id != request.id) return@LaunchedEffect
                if (resolved == null) { dismiss(request.id); return@LaunchedEffect }
                ready = resolved
            }
            BackHandler(enabled = canGoBack || pendingHost != null) {
                val pending = pendingHost
                if (pending != null) dismiss(pending.id) else sharedBack()
            }
            CompositionLocalProvider(
                LocalStartupTiming provides startup,
                LocalDeviceHostPort provides device,
                LocalMediaHostPort provides media,
                LocalProjectionHostPort provides projection,
                LocalCurrentMediaHostPort provides currentMedia,
                LocalMallHostPort provides mall,
                LocalProfileHostPort provides profile,
                LocalPhoneLoginHostPort provides phoneLogin,
                LocalVehicleSettingsPlatformPort provides vehicleSettings,
                LocalSystemHostPort provides systemHost,
                LocalHistoryHostPort provides history,
                LocalRidePosterShare provides remember { RidePosterShare { shareRidePoster(it) } },
            ) {
                ZeehoCouiApp(
                    repository = runtime.repository,
                    files = runtime.files,
                    initialRefresh = initialRefresh,
                    iosDiagnosticsEnabled = false,
                    capabilities = AppHostCapabilities(androidSystem = true, widgets = true, androidProjection = true, carWithin = true, meterApps = true, tasks = true, platform = AppHostPlatform.Android),
                    projectionHost = projection,
                    onDarkChanged = ::systemBars,
                    onActiveRouteChanged = { foregroundRoute = it.substringBefore('/').substringBefore('?') },
                    hostRequest = ready,
                    hostRequestCurrent = { intents.isCurrent(it, runtime.repository.state.value) },
                    consumeHostControl = { request, action -> intents.consumeShortcut(request, runtime.repository.state.value, action) },
                    onDismissHostRequest = ::dismiss,
                    onBackHandler = { enabled, action -> canGoBack = enabled; sharedBack = action },
                )
            }
        }
    }

    private fun systemBars(dark: Boolean) {
        // 应用内主题可能被固定成与系统相反的深浅：XML 的 values-night 兜不住。窗口底色跟随
        // 已解析的主题，冷启动后的窗口重现（返回子页、压缩恢复）不再闪一下浅色底。
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(
            ContextCompat.getColor(this, if (dark) R.color.page_dark else R.color.page_light),
        ))
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
        )
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }

    private fun accept(incoming: Intent?) {
        pendingHost?.let { intents.dismiss(it.id) }
        pendingHost = intents.take(incoming)
        setIntent(Intent(this, CouiMainActivity::class.java).setAction(Intent.ACTION_MAIN))
    }

    private fun dismiss(id: String) {
        intents.dismiss(id)
        if (pendingHost?.id == id) pendingHost = null
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); accept(intent) }
    override fun onPause() {
        if (::intents.isInitialized) intents.clear()
        pendingHost = null
        super.onPause()
    }
    override fun onDestroy() {
        foregroundRefresh?.cancel()
        if (::systemHost.isInitialized) systemHost.close()
        if (::runtime.isInitialized) runtime.close()
        UpdateChecker.onHostDestroyed(this)
        super.onDestroy()
    }
    override fun onResume() {
        super.onResume()
        BackgroundProtection.onForeground(this)
        UpdateChecker.onResume(this)
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (AppLogExport.onActivityResult(requestCode, resultCode, data)) return
    }
}
