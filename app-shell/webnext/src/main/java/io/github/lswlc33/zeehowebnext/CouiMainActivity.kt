package io.github.lswlc33.zeehowebnext

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.ui.LocalHistoryHostPort
import io.github.lswlc33.zeehocoui.ui.ZeehoCouiApp
import kotlinx.coroutines.*

/** Lifecycle, permissions, intents and native services only; all screens live in commonMain. */
class CouiMainActivity : ComponentActivity() {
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
        super.onCreate(savedInstanceState)
        DialogCoordinator.bindNative(this)
        nativeBridge = AndroidKmpNativeBridge(this)
        archiveBridge = AndroidSystemArchiveBridge(this, nativeBridge)
        val store = AndroidSecureAppStore(this, storageBridge = archiveBridge)
        // SAF callbacks are registered in CREATED, before the first composition can resume.
        runtime = AndroidKmpRuntime(this, secureStore = store)
        systemHost = AndroidSystemHostPort(this, runtime.repository, store, archiveBridge)
        intents = AndroidKmpIntentBridge(this)
        if (savedInstanceState == null) accept(intent)
        nativeBridge.bind(runtime.repository, lifecycleScope)
        AndroidKmpStatusFeed(this, runtime.repository).bind(lifecycleScope)
        foregroundRefresh = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // Resume is a freshness boundary: refresh once before entering the steady-state interval.
                // The repository keeps identity/owner/VIN guards and ignores unsuccessful observations.
                while (isActive) {
                    if (foregroundRoute !in setOf("big_map", "location") && runtime.repository.state.value.accountsLoaded && runtime.repository.state.value.account != null) {
                        try { runtime.repository.refreshForeground() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Silent polling keeps existing UI state; explicit refresh exposes retry feedback. */ }
                    }
                    if (!isActive) break
                    delay(30_000)
                }
            }
        }
        setContent {
            val device = rememberAndroidDeviceHostPort(runtime.repository)
            val media = rememberAndroidMediaHostPort(runtime.repository)
            val mall = rememberAndroidMallHostPort()
            val profile = rememberAndroidProfileHostPort(runtime.repository)
            val phoneLogin = remember(runtime.repository) { AndroidPhoneLoginHostPort(this, runtime.repository) }
            val vehicleSettings = rememberAndroidVehicleSettingsPlatformPort(runtime.repository)
            val history = remember(runtime.repository) { AndroidHistoryHostPort(this, runtime.repository) }
            val request = pendingHost
            LaunchedEffect(request?.id) {
                if (request != null && request.identity == null && request.kind != AppHostRequestKind.OpenRoute) {
                    val resolved = intents.resolve(request, runtime.repository)
                    if (pendingHost?.id == request.id) pendingHost = resolved
                }
            }
            BackHandler(enabled = canGoBack || pendingHost != null) {
                val pending = pendingHost
                if (pending != null) dismiss(pending.id) else sharedBack()
            }
            CompositionLocalProvider(
                LocalDeviceHostPort provides device,
                LocalMediaHostPort provides media,
                LocalMallHostPort provides mall,
                LocalProfileHostPort provides profile,
                LocalPhoneLoginHostPort provides phoneLogin,
                LocalVehicleSettingsPlatformPort provides vehicleSettings,
                LocalSystemHostPort provides systemHost,
                LocalHistoryHostPort provides history,
            ) {
                ZeehoCouiApp(
                    repository = runtime.repository,
                    files = runtime.files,
                    iosDiagnosticsEnabled = false,
                    capabilities = AppHostCapabilities(androidSystem = true, widgets = true, androidProjection = true),
                    onDarkChanged = ::systemBars,
                    onActiveRouteChanged = { foregroundRoute = it.substringBefore('/').substringBefore('?') },
                    hostRequest = pendingHost,
                    hostRequestCurrent = { intents.isCurrent(it, runtime.repository.state.value) },
                    consumeHostControl = { request, action -> intents.consumeShortcut(request, runtime.repository.state.value, action) },
                    onDismissHostRequest = ::dismiss,
                    onBackHandler = { enabled, action -> canGoBack = enabled; sharedBack = action },
                )
            }
        }
    }

    private fun systemBars(dark: Boolean) {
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
