package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.ComposeProbe
import org.json.JSONObject

/** 合成 6Hz BLE 样本与秒级刷新；不使用真实账号、车辆或采样值。 */
internal object GaugeClockProbe {
    var at = 100_000L
    fun currentTimeMillis() = at
}
private var checks = 0
private fun expectGaugeClock(value: Boolean, reason: String) {
    checks++
    check(value) { "GAUGE_CLOCK_ASSERT: $reason" }
}
private fun snapshot(at: Long): JSONObject = JSONObject()
    .put("state", "ready").put("connected", true).put("authenticated", true).put("authorizationFresh", true)
    .put("dashRunning", true).put("dashConfirmed", true).put("dashSeen", true).put("telemetryRunning", true)
    .put("telemetry", JSONObject().put("speedKph", 12.5).put("socPercent", 76).put("modeRaw", 15))
    .put("telemetryTimes", JSONObject().put("speedKph", at).put("socPercent", at).put("modeRaw", at))

fun main() {
    ComposeProbe.reset()
    fun render(sample: JSONObject, now: Long, pulse: Int): GaugeClockRender {
        GaugeClockProbe.at = now
        ComposeProbe.begin()
        return renderGaugeClock(sample, pulse)
    }
    val start = 100_000L
    var pulse = 0
    var last: JSONObject? = null
    for (frame in 0 until 72) {
        val sampledAt = start + frame * 167L
        val renderedAt = sampledAt + 8L
        pulse = ((renderedAt - start) / 1000L).toInt()
        val sample = snapshot(sampledAt)
        last = sample
        val value = render(sample, renderedAt, pulse)
        expectGaugeClock(value.speed == 12.5, "第 $frame 帧持续来数时不能被上一秒的显示时钟隐藏")
        expectGaugeClock(value.mode == 15.0 && value.soc == 76.0, "车速/模式/电量使用同一真实显示时间")
        expectGaugeClock(value.status == "live", "稳定连接不能在 live/expired 间周期跳变")
        expectGaugeClock(value.renderedAt == renderedAt, "每次样本刷新都重新读取当前时间")
    }
    val sample = requireNotNull(last)
    val sampledAt = sample.getJSONObject("telemetryTimes").getLong("speedKph")
    val expired = render(sample, sampledAt + CouiGaugePolicy.FRESH_MS + 1, pulse + 6)
    expectGaugeClock(expired.speed == null && expired.status == "expired", "停帧后秒级刷新仍让陈旧读数失效")
    val rewind = render(sample, sampledAt - 1, pulse + 7)
    expectGaugeClock(rewind.speed == null, "系统时间回退时不抬高显示时间、不接受未来样本")
    sample.put("authenticated", false)
    val revoked = render(sample, sampledAt + 100, pulse + 8)
    expectGaugeClock(revoked.speed == null && revoked.status == "disconnected", "真实认证失效仍立即隐藏数据")
    ComposeProbe.reset()
    println("COUI 仪表显示时钟契约通过：$checks 项（合成连续数据；未验真实 BLE）")
}
