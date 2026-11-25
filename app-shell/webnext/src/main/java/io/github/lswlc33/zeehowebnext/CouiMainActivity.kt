package io.github.lswlc33.zeehowebnext

import android.content.Intent
import androidx.compose.runtime.mutableIntStateOf
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import io.github.suqi8.coui.kmp.theme.COUITheme

class CouiMainActivity : ComponentActivity() {
    private val backgroundRequests = mutableIntStateOf(0)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == BackgroundTileService.OPEN_SETTINGS) backgroundRequests.intValue++
    }

    override fun onStart() {
        super.onStart()
        AppState.foreground = true
    }

    override fun onStop() {
        AppState.foreground = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == BackgroundTileService.OPEN_SETTINGS) backgroundRequests.intValue++
        // 原生页面只绑定更新窗口；不请求旧面板公告，也不在空账号首次启动申请通知权限。
        DialogCoordinator.bindNative(this)
        setContent {
            val repository = remember { CouiRepository(applicationContext) }
            CouiDashboard(repository, backgroundRequest = backgroundRequests.intValue) { dark ->
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                )
                if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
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
}
