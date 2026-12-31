package io.github.lswlc33.zeehowebnext

/** 仅记录用户明确开始、调节和提交的动作，不补点、不推测缺口。 */
internal class CouiCaptchaAdjustment(
    val startTime: Long,
    private val startUptime: Long,
    private val maxLeft: Int,
) {
    data class Sample(val type: String, val x: Int, val elapsed: Long)

    private val samples = mutableListOf(Sample("down", 0, 0))
    private var finished = false
    val canSubmit: Boolean get() = !finished && samples.size > 1
    val position: Int get() = samples.last().x

    fun move(target: Int, uptime: Long): Boolean {
        val next = target.coerceIn(0, maxLeft)
        if (finished || next == position || samples.size >= 4095) return false
        samples += sample("move", next, uptime)
        return true
    }

    fun finish(uptime: Long): List<Sample>? {
        if (!canSubmit) return null
        finished = true
        return samples + sample("up", position, uptime)
    }

    private fun sample(type: String, x: Int, uptime: Long): Sample =
        Sample(type, x, (uptime - startUptime).coerceAtLeast(samples.last().elapsed))
}
