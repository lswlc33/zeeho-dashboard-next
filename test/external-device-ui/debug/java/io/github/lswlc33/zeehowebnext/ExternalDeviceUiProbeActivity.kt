package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Compiled only by the opt-in external UI init; never a normal application entry. */
class ExternalDeviceUiProbeActivity : ComponentActivity() {
    @Volatile var actualRoute: String = "not-rendered"
        private set
    @Volatile var ready: Boolean = false
        private set
    @Volatile var currentController: ExternalDeviceController? = null
        private set
    val pageBackCalls = AtomicInteger()
    var probeDark: Boolean = false
        private set
    var probeFont: Float = 1f
        private set

    override fun attachBaseContext(newBase: Context) {
        val config = Configuration(newBase.resources.configuration).apply {
            setLocale(Locale.SIMPLIFIED_CHINESE)
        }
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(BuildConfig.DEBUG && packageName.endsWith(".externalprobe"))
        ExternalDeviceUiFixtures.requireIsolated(applicationContext)
        val route = intent.getStringExtra("route") ?: "empty"
        require(route in setOf("empty", "preview", "devices")) { "Unknown external UI route: $route" }
        probeDark = intent.getBooleanExtra("dark", false)
        probeFont = intent.getFloatExtra("font", 1f).also { require(it in 1f..2f) }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { probeDark },
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { probeDark },
        )
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent {
            val theme = rememberCouiThemeController(if (probeDark) "dark" else "light", accentColor("blue"))
            COUITheme(controller = theme) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, probeFont)) {
                    when (route) {
                        "empty" -> RealEmptyPage()
                        "preview" -> PreviewPage()
                        "devices" -> SyntheticDevicesPage()
                    }
                }
            }
        }
    }

    @Composable
    private fun RealEmptyPage() {
        // Explicitly absent VIN: production failclosed empty state, with no BLE permissions.
        val controller = remember { ExternalDeviceController(this@ExternalDeviceUiProbeActivity, null) { false } }
        DisposableEffect(controller) { onDispose { controller.close() } }
        CouiExternalDevicesPage(controller, onBack = { pageBackCalls.incrementAndGet() }, modifier = Modifier.fillMaxSize())
        SideEffect {
            currentController = controller
            actualRoute = "empty/CouiExternalDevicesPage/no-current-VIN"
            ready = true
        }
    }

    @Composable
    private fun PreviewPage() {
        CouiPage(title = stringResource(R.string.external_probe_preview_title), onBack = { pageBackCalls.incrementAndGet() }) {
            item(key = "synthetic_notice") {
                Text(stringResource(R.string.external_probe_preview_note),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            }
            item(key = "real_shared_card") {
                CouiExternalTelemetryCard(
                    state = ExternalDeviceUiFixtures.previewState(), onClick = {},
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                )
            }
        }
        SideEffect {
            actualRoute = "preview/CouiExternalTelemetryCard/synthetic-six-metrics"
            ready = true
        }
    }

    @Composable
    private fun SyntheticDevicesPage() {
        // Deliberately NOT the foreground/lifecycle remember factory on this fixture route.
        val context = this@ExternalDeviceUiProbeActivity
        val controller = remember { ExternalDeviceController(context, "SYNTHETIC-EXTERNAL-UI-VIN") { true }.also { it.disconnect() } }
        CouiExternalDevicesPage(controller, onBack = { pageBackCalls.incrementAndGet() }, modifier = Modifier.fillMaxSize())
        DisposableEffect(controller) { onDispose { controller.close() } }
        LaunchedEffect(controller) {
            // Page DisposableEffect refreshes environment first; inject only after that has settled.
            withFrameNanos { }
            withFrameNanos { }
            ExternalDeviceUiFixtures.injectList(controller, context)
            currentController = controller
            actualRoute = "devices/CouiExternalDevicesPage/nonforeground-private-state-fixture"
            ready = true
        }
    }
}
