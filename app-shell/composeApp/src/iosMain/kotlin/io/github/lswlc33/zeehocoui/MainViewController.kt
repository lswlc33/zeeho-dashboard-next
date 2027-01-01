@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import io.github.lswlc33.zeehocoui.surfaces.IosSystemSurfacesDelegate
import io.github.lswlc33.zeehocoui.surfaces.IosPlatformSystemSurfaces
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import androidx.compose.ui.window.ComposeUIViewController
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.KtorAppTransport
import io.github.lswlc33.zeehocoui.data.generatedProtocolCredentials
import androidx.compose.runtime.LaunchedEffect
import io.github.lswlc33.zeehocoui.platform.IosAppPlatform
import io.github.lswlc33.zeehocoui.platform.IosHistoryHostPort
import io.github.lswlc33.zeehocoui.platform.IosMediaHostPort
import io.github.lswlc33.zeehocoui.platform.MediaProjectionHostAdapter
import io.github.lswlc33.zeehocoui.platform.IosCarPlayDelegate
import io.github.lswlc33.zeehocoui.platform.IosScreenCastDelegate
import io.github.lswlc33.zeehocoui.platform.IosNativeCarPlayBridge
import io.github.lswlc33.zeehocoui.platform.IosMeterAppsDelegate
import io.github.lswlc33.zeehocoui.platform.IosDeviceHostPort
import io.github.lswlc33.zeehocoui.platform.IosPhoneLoginHostPort
import io.github.lswlc33.zeehocoui.platform.IosProfileHostPort
import io.github.lswlc33.zeehocoui.platform.IosSystemHostPort
import io.github.lswlc33.zeehocoui.platform.LocalDeviceHostPort
import io.github.lswlc33.zeehocoui.platform.IosMallHostPort
import io.github.lswlc33.zeehocoui.platform.LocalMallHostPort
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import io.github.lswlc33.zeehocoui.platform.LocalCurrentMediaHostPort
import io.github.lswlc33.zeehocoui.platform.NoCurrentMediaHostPort
import io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIApplicationState
import io.github.lswlc33.zeehocoui.platform.IosPlatformFileExchange
import io.github.lswlc33.zeehocoui.platform.IosVehicleSettingsPlatformPort
import io.github.lswlc33.zeehocoui.platform.LocalPhoneLoginHostPort
import io.github.lswlc33.zeehocoui.platform.LocalProfileHostPort
import io.github.lswlc33.zeehocoui.platform.LocalVehicleSettingsPlatformPort
import io.github.lswlc33.zeehocoui.platform.KeychainAppStore
import io.github.lswlc33.zeehocoui.platform.createIosHttpClient
import io.github.lswlc33.zeehocoui.ui.LocalHistoryHostPort
import io.github.lswlc33.zeehocoui.platform.LocalIosCarPlayBridge
import io.github.lswlc33.zeehocoui.ui.ZeehoCouiApp
import platform.UIKit.UIViewController

/** Native SwiftUI host entry point. No network, accounts or permissions are activated here. */
public fun MainViewController(): UIViewController = createMainViewController(null)

public fun MainViewController(delegate: IosSystemSurfacesDelegate): UIViewController = createMainViewController(delegate)

public fun MainViewController(delegate: IosSystemSurfacesDelegate, carPlay: IosCarPlayDelegate): UIViewController =
    createMainViewController(delegate, carPlay = carPlay)

public fun MainViewController(delegate: IosSystemSurfacesDelegate, carPlay: IosCarPlayDelegate,
    screenCast: IosScreenCastDelegate, meterApps: IosMeterAppsDelegate): UIViewController =
    createMainViewController(delegate, carPlay = carPlay, screenCast = screenCast, meterApps = meterApps)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun createMainViewController(
    delegate: IosSystemSurfacesDelegate?,
    carPlay: IosCarPlayDelegate? = null,
    screenCast: IosScreenCastDelegate? = null,
    meterApps: IosMeterAppsDelegate? = null,
): UIViewController {
    var controller: UIViewController? = null
    val compose = ComposeUIViewController(configure = { parallelRendering = false }) {
        val platform = remember { IosAppPlatform() }
        val client = remember { createIosHttpClient() }
        val transport = remember { KtorAppTransport(client, platform, generatedProtocolCredentials()) }
        val repository = remember { AppRepository(KeychainAppStore(), platform, transport, snapshotDispatcher = kotlinx.coroutines.Dispatchers.Default) }
        val files = remember { IosPlatformFileExchange { controller } }
        val systemHostPort = remember(repository, files, delegate) { IosSystemHostPort(repository, files, delegate?.appGroupIdentifier()) }
        val surfaces = remember(repository, delegate) { delegate?.let {
            SystemSurfacesController(repository, IosPlatformSystemSurfaces(it), platform, generatedProtocolCredentials(),
                syncWidgetsByDefault = true)
        } }
        val deviceHostPort = remember(repository, meterApps, surfaces) {
            IosDeviceHostPort(repository, meterApps, { controller }, surfaces)
        }
        val profilePort = remember(repository, client) { IosProfileHostPort(repository, client) }
        val carPlayBridge = remember(carPlay) { carPlay?.let { IosNativeCarPlayBridge(it) } }
        val mediaPort = remember(repository, client, screenCast, carPlayBridge, meterApps) {
            IosMediaHostPort(repository, client, { controller }, screenCast, carPlayBridge).also { it.wallpaperWifi = meterApps }
        }
        val projectionHost = remember(mediaPort, carPlayBridge) {
            MediaProjectionHostAdapter(mediaPort, carPlayBridge ?: io.github.lswlc33.zeehocoui.platform.NoIosCarPlayBridge)
        }
        val mallPort = remember(repository, client) { IosMallHostPort(repository, client) }
        val vehicleSettingsPort = remember { IosVehicleSettingsPlatformPort() }
        val historyPort = remember(repository, delegate) { IosHistoryHostPort(repository, delegate?.appGroupIdentifier()) }
        val phoneLoginPort = remember(repository, client) { IosPhoneLoginHostPort(repository, client) }
        val scope = rememberCoroutineScope()

        LaunchedEffect(repository, projectionHost) {
            repository.state.collect {
                val session = projectionHost.snapshot.value
                val owner = session.request?.identity ?: return@collect
                if (session.active && !repository.featureIdentityCurrent(owner)) projectionHost.stop()
            }
        }
        LaunchedEffect(repository, historyPort) {
            repository.state.collect { state ->
                // Ledger parsing and NSUserDefaults.synchronize() are synchronous; keep them
                // off the Compose/UIKit dispatcher so refresh bursts cannot block a frame.
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    historyPort.recordObservation(state)
                }
            }
        }
        LaunchedEffect(repository) {
            while (isActive) {
                delay(30_000)
                val active = UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive
                val cur = repository.state.value
                if (active && cur.accountsLoaded && cur.account != null) {
                    try { repository.refreshForeground() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Silent foreground polling matches Android CouiMainActivity. */ }
                }
            }
        }
        DisposableEffect(repository, scope, surfaces) {
            val center = NSNotificationCenter.defaultCenter
            val retryIfStorageBlocked: (platform.Foundation.NSNotification?) -> Unit = {
                val cur = repository.state.value
                if (!cur.accountsLoaded && !cur.busy && cur.error.startsWith("STORAGE_READ")) {
                    scope.launch { try { repository.loadAndRefresh() } catch (_: Exception) { } }
                }
            }
            val activeObserver = center.addObserverForName(
                name = UIApplicationDidBecomeActiveNotification,
                `object` = null,
                queue = NSOperationQueue.mainQueue,
                usingBlock = { notification ->
                    retryIfStorageBlocked(notification)
                    if (surfaces != null) scope.launch {
                        surfaces.readRuntime()
                        val runtime = surfaces.state.value
                        if (runtime.enabled && runtime.liveActivityOutcome in setOf("requires_foreground", "request_failed", "source_stale")) {
                            if (runtime.liveActivityOutcome == "source_stale") {
                                try { repository.refreshForeground() }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: io.github.lswlc33.zeehocoui.data.AppFailure) { /* Next foreground poll will retry. */ }
                            } else surfaces.synchronize()
                        }
                    }
                },
            )
            val unlockObserver = center.addObserverForName(
                name = UIApplicationProtectedDataDidBecomeAvailable,
                `object` = null,
                queue = NSOperationQueue.mainQueue,
                usingBlock = retryIfStorageBlocked,
            )
            onDispose {
                center.removeObserver(activeObserver)
                center.removeObserver(unlockObserver)
            }
        }
        DisposableEffect(client, transport, surfaces) {
            surfaces?.start(scope)
            onDispose { surfaces?.stop(); transport.close(); client.close() }
        }
        CompositionLocalProvider(
            LocalSystemHostPort provides systemHostPort,
            LocalDeviceHostPort provides deviceHostPort,
            LocalProfileHostPort provides profilePort,
            LocalMediaHostPort provides mediaPort,
            io.github.lswlc33.zeehocoui.platform.LocalProjectionHostPort provides projectionHost,
            LocalCurrentMediaHostPort provides NoCurrentMediaHostPort,
            LocalMallHostPort provides mallPort,
            LocalVehicleSettingsPlatformPort provides vehicleSettingsPort,
            LocalHistoryHostPort provides historyPort,
            LocalPhoneLoginHostPort provides phoneLoginPort,
            LocalIosCarPlayBridge provides (carPlayBridge ?: io.github.lswlc33.zeehocoui.platform.NoIosCarPlayBridge),
        ) {
            ZeehoCouiApp(repository, files, surfaces = surfaces,
                projectionHost = projectionHost,
                iosDiagnosticsEnabled = true,
                capabilities = io.github.lswlc33.zeehocoui.platform.AppHostCapabilities(
                    meterApps = meterApps != null, diagnostics = true, widgets = surfaces != null, carWithin = false, carPlay = carPlayBridge != null, tasks = true, captureManual = true, androidProjection = screenCast != null, platform = io.github.lswlc33.zeehocoui.platform.AppHostPlatform.Ios))
        }
    }
    controller = compose
    return compose
}
