package io.github.lswlc33.zeehowebnext

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.theme.COUITheme

/** 仅 -I 显式启用的独立包测试；空仓库不 initialize，轨迹完全合成。 */
class CouiFeatureCompletionActivity : ComponentActivity() {
    var showTrack by mutableStateOf(true)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName.endsWith(".featureprobe"))
        requestedOrientation = if (intent.getBooleanExtra("landscape", false)) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        enableEdgeToEdge()
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !intent.getBooleanExtra("dark", false)
            isAppearanceLightNavigationBars = !intent.getBooleanExtra("dark", false)
        }
        val repository = CouiRepository(this)
        setContent {
            val controller = rememberCouiThemeController(
                if (intent.getBooleanExtra("dark", false)) "dark" else "light", Color(0xFF22C55E),
            )
            COUITheme(controller = controller) {
                CompositionLocalProvider(LocalCouiBlurEnabled provides true, LocalCOUIMaterialEffectEnabled provides true) {
                    Scaffold {
                        when (intent.getStringExtra("page")) {
                            "gauge" -> CouiGaugePage(repository, { finish() })
                            "widgets" -> CouiWidgetSettingsPage(repository, { finish() })
                            else -> if (showTrack) {
                                val track = remember { RideTrackPolicy.parse(SYNTHETIC_TRACK) }
                                CouiRideTrackPlayer(track, onBack = { finish() })
                            }
                        }
                    }
                }
            }
        }
    }
    companion object {
        // 完全合成的位置和毫秒时间，不能引用真实账号、VIN 或骑行数据。
        private const val SYNTHETIC_TRACK = "12.0,8.0,10,1700000000000,0&12.0010,8.0002,20,1700000010000,114&12.0016,8.0012,30,1700000020000,244&12.0028,8.0016,28,1700000030000,384&12.0035,8.0008,22,1700000045000,502&12.0048,8.0010,25,1700000060000,647"
    }
}
