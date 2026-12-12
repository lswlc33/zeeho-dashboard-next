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
import io.github.lswlc33.zeehocoui.platform.IosProfileHostPort
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import io.github.lswlc33.zeehocoui.platform.IosPlatformFileExchange
import io.github.lswlc33.zeehocoui.platform.IosVehicleSettingsPlatformPort
import io.github.lswlc33.zeehocoui.platform.LocalProfileHostPort
import io.github.lswlc33.zeehocoui.platform.LocalVehicleSettingsPlatformPort
import io.github.lswlc33.zeehocoui.platform.KeychainAppStore
import io.github.lswlc33.zeehocoui.platform.createIosHttpClient
import io.github.lswlc33.zeehocoui.ui.LocalHistoryHostPort
import io.github.lswlc33.zeehocoui.ui.ZeehoCouiApp
import platform.UIKit.UIViewController

/** Native SwiftUI host entry point. No network, accounts or permissions are activated here. */
public interface IosCarPlayDelegate {
    public fun openCarPlay(dark: Boolean, colors: Map<String, String>)
}

public fun MainViewController(): UIViewController = createMainViewController(null)

public fun MainViewController(delegate: IosSystemSurfacesDelegate): UIViewController = createMainViewController(delegate)

public fun MainViewController(delegate: IosSystemSurfacesDelegate, carPlay: IosCarPlayDelegate): UIViewController =
    createMainViewController(delegate, carPlay)

private fun createMainViewController(
    delegate: IosSystemSurfacesDelegate?,
    carPlay: IosCarPlayDelegate? = null,
): UIViewController {
    var controller: UIViewController? = null
    val compose = ComposeUIViewController {
        val platform = remember { IosAppPlatform() }
        val client = remember { createIosHttpClient() }
        val transport = remember { KtorAppTransport(client, platform, generatedProtocolCredentials()) }
        val repository = remember { AppRepository(KeychainAppStore(), platform, transport, snapshotDispatcher = kotlinx.coroutines.Dispatchers.Default) }
        val files = remember { IosPlatformFileExchange { controller } }
        val profilePort = remember(repository, client) { IosProfileHostPort(repository, client) }
        val mediaPort = remember(repository, client) { IosMediaHostPort(repository, client) }
        val vehicleSettingsPort = remember { IosVehicleSettingsPlatformPort() }
        val historyPort = remember(repository) { IosHistoryHostPort(repository) }
        val scope = rememberCoroutineScope()
        val surfaces = remember(repository, delegate) { delegate?.let {
            SystemSurfacesController(repository, IosPlatformSystemSurfaces(it), platform, generatedProtocolCredentials())
        } }
        LaunchedEffect(repository, historyPort) {
            repository.state.collect { state -> historyPort.recordObservation(state) }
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
        DisposableEffect(client, transport, surfaces) {
            surfaces?.start(scope)
            onDispose { surfaces?.stop(); transport.close(); client.close() }
        }
        CompositionLocalProvider(
            LocalProfileHostPort provides profilePort,
            LocalMediaHostPort provides mediaPort,
            LocalVehicleSettingsPlatformPort provides vehicleSettingsPort,
            LocalHistoryHostPort provides historyPort,
        ) {
            ZeehoCouiApp(repository, files, surfaces = surfaces, openCarPlay = carPlay?.let { it::openCarPlay },
                iosDiagnosticsEnabled = true,
                capabilities = io.github.lswlc33.zeehocoui.platform.AppHostCapabilities(
                    diagnostics = true, widgets = surfaces != null, carPlay = carPlay != null))
        }
    }
    controller = compose
    return compose
}
