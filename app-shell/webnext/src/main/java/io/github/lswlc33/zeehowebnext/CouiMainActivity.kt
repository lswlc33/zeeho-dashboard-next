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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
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
                CouiDashboard(repository, backgroundRequest = backgroundRequests.intValue,
                    foregroundOpen = foregroundOpens.intValue, onDarkChanged = systemBars)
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
