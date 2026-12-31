package io.github.lswlc33.zeehowebnext

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import org.json.JSONObject
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/** 仅隔离包启用；合成连接标记，不读取账号或创建 BLE 连接。 */
class CouiGaugeLifecycleProbeActivity : ComponentActivity() {
    class ProbeOwner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
        init { lifecycle.currentState = Lifecycle.State.RESUMED }
    }
    val owner = mutableStateOf(ProbeOwner())
    val identity = mutableStateOf(1L)
    val mounted = mutableStateOf(true)
    val revision = mutableStateOf(0)
    val foreground = mutableListOf<Boolean>()
    var retirements = 0
    var connected = true
    var callbackRevision = -1
    val clockProjection = mutableStateOf<JSONObject?>(null)
    val clockPulse = mutableStateOf(0)
    internal var clockResult: CouiGaugeClockProbeResult? = null
    val pollingOwner = ProbeOwner()
    var pollCount = 0
    val pollMount = mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val currentRevision = revision.value
            if (pollMount.value) CouiPagePolling(1_000, pollingOwner.lifecycle) { pollCount++ }
            clockProjection.value?.let { snapshot ->
                val result = renderCouiGaugeClockProbe(snapshot, clockPulse.value)
                SideEffect { clockResult = result }
            }
            if (mounted.value) ObserveCouiGaugeLifecycle(listOf(identity.value), owner.value.lifecycle,
                onResumed = {
                    foreground += it
                    callbackRevision = currentRevision
                    if (!it) connected = false
                },
                onRetired = { retirements++; connected = false },
            )
        }
    }
}
