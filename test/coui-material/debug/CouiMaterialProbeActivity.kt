@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package io.github.lswlc33.zeehowebnext

import android.graphics.Rect
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBar
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.isRuntimeShaderSupported
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.overlay.OverlayListPopup
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.LocalRootPopupHostInsideBackdrop
import java.util.concurrent.atomic.AtomicInteger

/** 专属离线合成条纹；不创建 Repository，不读账号、不发送请求。仅 init 脚本显式纳入。 */
class CouiMaterialProbeActivity : ComponentActivity() {
    var phase by mutableIntStateOf(0)
    val draws = AtomicInteger()
    val facts = linkedMapOf<String, String>()
    val layers = linkedMapOf<String, LayerBackdrop?>()
    var sample = Rect()
    private val enabled get() = intent.getBooleanExtra("blur", true)
    private val surface get() = intent.getStringExtra("surface") ?: "dialog"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName.endsWith(".materialprobe"))
        enableEdgeToEdge()
        setContent {
            val controller = rememberCouiThemeController(
                if (intent.getBooleanExtra("dark", false)) "dark" else "light",
                // 合成探针显式选一枚主题色（green = 0xFF22C55E），核实非 Monet 的色族接线。
                "green",
            )
            COUITheme(controller = controller) {
                CompositionLocalProvider(
                    LocalCouiBlurEnabled provides enabled,
                    LocalCOUIMaterialEffectEnabled provides true,
                ) {
                    Probe()
                }
            }
        }
    }

    private fun Modifier.sampleRegion() = onGloballyPositioned { coordinates ->
        val bounds = coordinates.boundsInWindow()
        sample = Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
    }

    @Composable
    private fun Observe(name: String) {
        val material = LocalMaterialBackdrop.current != null
        val popup = LocalPopupMaterialBlur.current != null
        val layer = LocalPageBackdrop.current
        val insideRoot = LocalRootPopupHostInsideBackdrop.current
        SideEffect {
            facts["$name.material"] = material.toString()
            facts["$name.popup"] = popup.toString()
            facts["$name.rootInside"] = insideRoot.toString()
            layers[name] = layer
        }
    }

    @Composable
    private fun Probe() {
        var visible by androidx.compose.runtime.remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            repeat(3) { withFrameNanos { } }
            visible = true
        }
        val colors = COUITheme.colorScheme
        SideEffect {
            facts["sdk"] = android.os.Build.VERSION.SDK_INT.toString()
            facts["runtimeShader"] = isRuntimeShaderSupported().toString()
            facts["isDark"] = colors.isDark.toString()
            facts["primary"] = colors.primary.toArgb().toUInt().toString(16)
            facts["page"] = colors.backgroundWithCard.toArgb().toUInt().toString(16)
            facts["surface"] = colors.surface.toArgb().toUInt().toString(16)
        }
        Scaffold {
            Observe("root")
            CouiNavigationMaterialHost(
                navigationBar = {
                    Observe("navigation")
                    if (surface == "view") {
                        FloatingNavigationBar(Modifier.align(Alignment.BottomCenter)) {
                            Spacer(Modifier.width(220.dp).height(64.dp).sampleRegion())
                        }
                    }
                },
            ) {
                if (surface == "topbar-refresh") {
                    CouiPage(
                        title = "Refresh probe",
                        topBarStyle = CouiTopBarStyle.Small,
                        actions = {
                            Observe("topBar")
                            Spacer(Modifier.width(112.dp).height(48.dp).sampleRegion())
                        },
                        onRefresh = {},
                    ) {
                        item {
                            Observe("content")
                            SignalCanvas(Modifier.fillMaxWidth().height(1800.dp))
                        }
                    }
                } else {
                CouiPageScaffold(
                    title = "Synthetic material probe",
                    topBarStyle = CouiTopBarStyle.Small,
                    actions = {
                        Observe("topBar")
                        Box(if (surface == "topbar") Modifier.width(112.dp).height(48.dp).sampleRegion() else Modifier.size(48.dp)) {
                            OverlayListPopup(show = visible && surface == "popup", onDismissRequest = {}) {
                                Spacer(Modifier.width(220.dp).height(140.dp).sampleRegion())
                            }
                        }
                    },
                ) { page ->
                    LaunchedEffect(surface) {
                        if (surface == "topbar") page.scrollBehavior.state.contentOffset = -400f
                    }
                    Observe("content")
                    SignalCanvas(Modifier.fillMaxSize())
                    CouiOverlayDialog(show = visible && surface == "dialog", onDismissRequest = {}) {
                        Observe("panel")
                        Spacer(Modifier.width(220.dp).height(140.dp).sampleRegion())
                    }
                    CouiBottomSheet(show = visible && surface == "sheet", onDismiss = {}) {
                        Observe("panel")
                        Spacer(Modifier.width(220.dp).height(140.dp).sampleRegion())
                    }
                }
                }
            }
        }
    }

    @Composable
    private fun SignalCanvas(modifier: Modifier) {
        val currentPhase = phase
        Canvas(modifier) {
            draws.incrementAndGet()
            // 4px 黑白细条纹叠加全场低频亮度阶跃；透明染色保留频率比，模糊降低它。
            var x = 0f
            while (x < size.width) {
                val level = 0.1f + currentPhase * 0.4f + (if ((x.toInt() / 4) % 2 == 0) 0f else 0.4f)
                drawRect(Color(level, level, level), Offset(x, 0f), Size(4f, size.height))
                x += 4f
            }
        }
    }
}
