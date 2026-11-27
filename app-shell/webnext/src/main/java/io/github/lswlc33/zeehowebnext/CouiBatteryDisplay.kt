package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 仅在展示边界投影，原始采样/积分与手填整包规格保持原口径。 */
internal fun batteryDisplayValue(value: Double?, field: String, scale: Int): Double? =
    value?.takeIf { it.isFinite() }?.let {
        if (field in setOf("a", "w", "ah", "kwh")) it * (if (scale == 2) 2 else 1) else it
    }

/** 配置修订只跟随双电/铭牌/串数，不因历史采样写盘反复启动计算器。 */
@Composable
internal fun rememberCouiBatteryConfigRevision(state: CouiState): Long {
    val context = LocalContext.current.applicationContext
    return key(context, couiBatteryIdentity(state)) {
        val revision by produceState(PanelStore.batteryConfigRevision(), context) {
            val changed = Runnable { value = PanelStore.batteryConfigRevision() }
            PanelStore.addBatteryConfigListener(changed)
            try {
                withContext(Dispatchers.IO) { PanelStore.warmBatteryDisplay(context) }
                changed.run()
                awaitDispose { PanelStore.removeBatteryConfigListener(changed) }
            } finally { PanelStore.removeBatteryConfigListener(changed) }
        }
        revision
    }
}

@Composable
internal fun rememberCouiBatteryScale(state: CouiState): Int {
    val context = LocalContext.current.applicationContext
    return key(context, couiBatteryIdentity(state)) {
        val scale by produceState(1, context) {
            val changed = Runnable { value = if (state.demo) 1 else PanelStore.batteryDisplayScale(context, state.selectedVin) }
            PanelStore.addBatteryDisplayListener(changed)
            try {
                withContext(Dispatchers.IO) { PanelStore.warmBatteryDisplay(context) }
                changed.run()
                awaitDispose { PanelStore.removeBatteryDisplayListener(changed) }
            } finally { PanelStore.removeBatteryDisplayListener(changed) }
        }
        scale
    }
}
