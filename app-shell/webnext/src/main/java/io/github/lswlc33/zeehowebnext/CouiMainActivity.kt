package io.github.lswlc33.zeehowebnext

import android.content.Intent
import androidx.compose.runtime.mutableIntStateOf
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

class CouiMainActivity : ComponentActivity() {
    private val backgroundRequests = mutableIntStateOf(0)
    private val foregroundOpens = mutableIntStateOf(0)
    private var shortcutRequest by mutableStateOf<CouiShortcutRequest?>(null)
    private var monitorRequest by mutableStateOf<CouiMonitorNotificationRoute?>(null)
    private val monitorVehicleOpens = mutableIntStateOf(0)

    private fun acceptMonitor(incoming: Intent?, restore: Boolean = false) {
        monitorRequest = if (restore) null else CouiMonitorNotificationRoute.take(incoming)
        if (incoming?.action == Notify.MONITOR_OPEN)
            setIntent(Intent(this, CouiMainActivity::class.java).setAction(Intent.ACTION_MAIN))
    }

    private fun acceptShortcut(incoming: Intent?, restore: Boolean = false) {
        shortcutRequest?.cancel()
        shortcutRequest = if (restore) null else CouiLauncherShortcuts.take(incoming)
        // Never retain a launcher command or untrusted extras in the task / recreation Intent.
        if (CouiShortcutCommands.parse(incoming?.action) != null) {
            setIntent(Intent(this, CouiMainActivity::class.java).setAction(Intent.ACTION_MAIN))
        }
    }

    override fun onPause() {
        shortcutRequest?.cancel()
        shortcutRequest = null
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptShortcut(intent)
        acceptMonitor(intent)
        if (intent.action == BackgroundTileService.OPEN_SETTINGS) backgroundRequests.intValue++
    }

    override fun onStart() {
        super.onStart()
        AppState.foreground = true
        // 壁纸/系统主题色可能在后台被改；回前台时让 Monet 色板缓存失效，下次组合重读一次。
        CouiSystemPaletteStore.invalidate()
        foregroundOpens.intValue++
    }

    override fun onStop() {
        AppState.foreground = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        acceptShortcut(intent, restore = savedInstanceState != null)
        acceptMonitor(intent, restore = savedInstanceState != null)
        if (intent?.action == BackgroundTileService.OPEN_SETTINGS) backgroundRequests.intValue++
        DialogCoordinator.bindNative(this)
        setContent {
            val prefs = remember { getSharedPreferences("coui_welcome", MODE_PRIVATE) }
            val stamp = remember { startupInstallStamp(this) }
            var accepted by remember(stamp) { mutableStateOf(prefs.getString("accepted_install", null) == stamp) }
            val systemBars: (Boolean) -> Unit = { dark ->
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                )
                if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            }
            if (!accepted) {
                CouiWelcome(onContinue = {
                    prefs.edit().putString("accepted_install", stamp).apply()
                    accepted = true
                }, onExit = { finish() }, onDarkChanged = systemBars)
            } else {
                val repository = remember { CouiRepository(applicationContext) }
                androidx.compose.foundation.layout.Box {
                    androidx.compose.runtime.key(monitorVehicleOpens.intValue) {
                        CouiDashboard(repository, backgroundRequest = backgroundRequests.intValue,
                            foregroundOpen = foregroundOpens.intValue, onDarkChanged = systemBars)
                    }
                    monitorRequest?.let { request ->
                        CouiMonitorNotificationPage(repository, request, onVehicleOpened = {
                            if (monitorRequest === request) {
                                monitorVehicleOpens.intValue++
                                backgroundRequests.intValue = 0
                                monitorRequest = null
                            }
                        }, onClose = { if (monitorRequest === request) monitorRequest = null })
                    }
                    shortcutRequest?.let { request ->
                        CouiShortcutPage(repository, request, onClose = {
                            request.cancel()
                            if (shortcutRequest === request) shortcutRequest = null
                        })
                    }
                }
            }
        }
    }

    override fun onDestroy() {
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
