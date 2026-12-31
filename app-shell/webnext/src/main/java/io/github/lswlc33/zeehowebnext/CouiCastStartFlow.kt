package io.github.lswlc33.zeehowebnext

/** Main-thread gate: a delivered consent result is not yet a ready projection. */
internal class CouiCastStartFlow<Owner>(
    private val ownerCurrent: (Owner) -> Boolean,
    private val onStageChanged: (Stage) -> Unit,
) {
    enum class Stage { IDLE, CONFIRMING, PREPARING, CONSENT, PROJECTION, STARTING }

    class Request<Owner> internal constructor(val owner: Owner, val tier: String)

    var request: Request<Owner>? = null
        private set
    var stage = Stage.IDLE
        private set
    val busy: Boolean get() = request != null

    fun begin(owner: Owner, tier: String): Request<Owner>? {
        if (busy || !ownerCurrent(owner)) return null
        return Request(owner, tier).also {
            request = it
            changeStage(Stage.CONFIRMING)
        }
    }

    fun confirm(expected: Request<Owner>): Boolean = transition(expected, Stage.CONFIRMING, Stage.PREPARING)

    fun awaitConsent(expected: Request<Owner>): Boolean = transition(expected, Stage.PREPARING, Stage.CONSENT)

    fun delivered(expected: Request<Owner>): Boolean = transition(expected, Stage.CONSENT, Stage.PROJECTION)

    fun takeStart(projectionReady: Boolean): Request<Owner>? {
        val current = request ?: return null
        if (!isCurrent(current) || !projectionReady || stage !in setOf(Stage.PREPARING, Stage.PROJECTION)) return null
        changeStage(Stage.STARTING)
        return current
    }

    fun isCurrent(expected: Request<Owner>): Boolean {
        if (request !== expected) return false
        if (ownerCurrent(expected.owner)) return true
        cancel(expected)
        return false
    }

    fun cancel(expected: Request<Owner>? = request): Boolean {
        if (expected == null || request !== expected) return false
        request = null
        changeStage(Stage.IDLE)
        return true
    }

    private fun transition(expected: Request<Owner>, from: Stage, to: Stage): Boolean {
        if (!isCurrent(expected) || stage != from) return false
        changeStage(to)
        return true
    }

    private fun changeStage(next: Stage) {
        stage = next
        onStageChanged(next)
    }
}
