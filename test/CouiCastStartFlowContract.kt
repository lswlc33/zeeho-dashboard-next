package io.github.lswlc33.zeehowebnext

// Owner labels below are synthetic test values, not account or vehicle identifiers.
private data class Owner(
    val account: String,
    val vehicle: String,
    val accountEpoch: Int,
    val vehicleEpoch: Int,
)

private class Harness(initialOwner: Owner) {
    var currentOwner = initialOwner
    val stages = mutableListOf<CouiCastStartFlow.Stage>()
    val flow = CouiCastStartFlow<Owner>(
        ownerCurrent = { it == currentOwner },
        onStageChanged = { stages += it },
    )
}

private fun expect(value: Boolean, label: String) {
    check(value) { label }
}

private fun syntheticOwnerA() = Owner("synthetic-account-a", "synthetic-vehicle-a", 1, 1)

private fun stageSequenceAndSingleStart() {
    val owner = syntheticOwnerA()
    val harness = Harness(owner)
    val flow = harness.flow
    val request = checkNotNull(flow.begin(owner, "high"))

    expect(flow.stage == CouiCastStartFlow.Stage.CONFIRMING, "begin must enter confirmation")
    expect(flow.takeStart(true) == null, "must not start before confirmation")
    expect(!flow.awaitConsent(request), "consent must not start before confirmation")
    expect(flow.begin(owner, "low") == null, "duplicate begin must be rejected")
    expect(flow.confirm(request), "confirmation must advance once")
    expect(!flow.confirm(request), "confirmation must not advance twice")
    expect(flow.takeStart(false) == null, "no projection must not start from preparing")
    expect(flow.awaitConsent(request), "confirmed request must await consent")
    expect(!flow.awaitConsent(request), "consent request must be one-shot")
    expect(flow.takeStart(true) == null, "consent stage must await delivered result")
    expect(flow.delivered(request), "consent delivery must advance once")
    expect(!flow.delivered(request), "consent delivery must not advance twice")
    expect(flow.takeStart(false) == null, "delivered consent is not projection readiness")

    val start = flow.takeStart(true)
    expect(start === request, "ready start must return the captured request")
    expect(start?.tier == "high", "start must retain captured quality tier")
    expect(flow.takeStart(true) == null, "start must be consumed exactly once")
    expect(
        harness.stages == listOf(
            CouiCastStartFlow.Stage.CONFIRMING,
            CouiCastStartFlow.Stage.PREPARING,
            CouiCastStartFlow.Stage.CONSENT,
            CouiCastStartFlow.Stage.PROJECTION,
            CouiCastStartFlow.Stage.STARTING,
        ),
        "normal request must follow the single stage sequence",
    )
}

private fun existingProjectionStartsFromPreparing() {
    val owner = syntheticOwnerA()
    val harness = Harness(owner)
    val flow = harness.flow
    val request = checkNotNull(flow.begin(owner, "balanced"))

    expect(flow.confirm(request), "existing projection path must still confirm")
    val start = flow.takeStart(true)
    expect(start === request, "ready existing projection must start from preparing")
    expect(start?.tier == "balanced", "existing projection path must retain tier")
    expect(flow.takeStart(true) == null, "existing projection start must be one-shot")
    expect(
        harness.stages == listOf(CouiCastStartFlow.Stage.CONFIRMING, CouiCastStartFlow.Stage.PREPARING, CouiCastStartFlow.Stage.STARTING),
        "existing projection must skip consent stages",
    )
}

private fun cancellationReleasesPendingRequest() {
    val cancelCases = listOf(
        "cancel" to CouiCastStartFlow.Stage.CONFIRMING,
        "failure" to CouiCastStartFlow.Stage.PREPARING,
        "timeout" to CouiCastStartFlow.Stage.CONSENT,
        "destroy" to CouiCastStartFlow.Stage.PROJECTION,
    )

    for ((reason, targetStage) in cancelCases) {
        val owner = syntheticOwnerA()
        val flow = Harness(owner).flow
        val request = checkNotNull(flow.begin(owner, "high"))
        when (targetStage) {
            CouiCastStartFlow.Stage.CONFIRMING -> Unit
            CouiCastStartFlow.Stage.PREPARING -> expect(flow.confirm(request), reason + " setup")
            CouiCastStartFlow.Stage.CONSENT -> {
                expect(flow.confirm(request), reason + " setup confirmation")
                expect(flow.awaitConsent(request), reason + " setup consent")
            }
            CouiCastStartFlow.Stage.PROJECTION -> {
                expect(flow.confirm(request), reason + " setup confirmation")
                expect(flow.awaitConsent(request), reason + " setup consent")
                expect(flow.delivered(request), reason + " setup delivery")
            }
            else -> error("unexpected cancellation stage: " + targetStage)
        }
        expect(flow.stage == targetStage, reason + " must be tested in its pending stage")
        expect(flow.cancel(request), reason + " must clear its pending request")
        expect(flow.request == null && !flow.busy, reason + " must release the gate")
        expect(flow.stage == CouiCastStartFlow.Stage.IDLE, reason + " must return to idle")
        expect(!flow.cancel(request), reason + " stale cancel must be rejected")

        val retry = flow.begin(owner, "low")
        expect(retry != null && retry !== request, reason + " must permit a fresh retry")
    }
}

private fun oldCallbacksCannotChangeNewRequest() {
    val owner = syntheticOwnerA()
    val flow = Harness(owner).flow
    val oldRequest = checkNotNull(flow.begin(owner, "old"))
    expect(flow.confirm(oldRequest), "old request confirmation")
    expect(flow.awaitConsent(oldRequest), "old request consent")
    expect(flow.delivered(oldRequest), "old request delivery")
    expect(flow.cancel(oldRequest), "old request cancellation")

    val newRequest = checkNotNull(flow.begin(owner, "new"))
    expect(!flow.isCurrent(oldRequest), "old callback must not be current")
    expect(!flow.confirm(oldRequest), "old confirm callback must be ignored")
    expect(!flow.awaitConsent(oldRequest), "old consent callback must be ignored")
    expect(!flow.delivered(oldRequest), "old delivery callback must be ignored")
    expect(!flow.cancel(oldRequest), "old cancellation must not cancel new request")
    expect(flow.request === newRequest, "old callbacks must preserve new request")
    expect(flow.stage == CouiCastStartFlow.Stage.CONFIRMING, "old callbacks must preserve new stage")

    expect(flow.confirm(newRequest), "new request must remain usable")
    expect(flow.awaitConsent(newRequest), "new request consent must proceed")
    expect(flow.delivered(newRequest), "new request delivery must proceed")
    expect(flow.takeStart(true) === newRequest, "new request must start after readiness")
}

private enum class OwnerChange { ACCOUNT_EPOCH, VEHICLE_EPOCH, A_TO_B_TO_A }

private fun changedOwner(initial: Owner, change: OwnerChange): Owner = when (change) {
    OwnerChange.ACCOUNT_EPOCH -> initial.copy(accountEpoch = initial.accountEpoch + 1)
    OwnerChange.VEHICLE_EPOCH -> initial.copy(vehicleEpoch = initial.vehicleEpoch + 1)
    OwnerChange.A_TO_B_TO_A -> {
        val intermediateB = initial.copy(
            account = "synthetic-account-b",
            vehicle = "synthetic-vehicle-b",
            accountEpoch = initial.accountEpoch + 1,
            vehicleEpoch = initial.vehicleEpoch + 1,
        )
        // Return to A's synthetic identity with newer epochs; the old A request stays stale.
        intermediateB.copy(
            account = initial.account,
            vehicle = initial.vehicle,
            accountEpoch = initial.accountEpoch + 2,
            vehicleEpoch = initial.vehicleEpoch + 2,
        )
    }
}

private fun ownerChangesInvalidateConsentAndReadyCallbacks() {
    for (change in OwnerChange.values()) {
        val initial = syntheticOwnerA()
        val consentHarness = Harness(initial)
        val consentFlow = consentHarness.flow
        val consentRequest = checkNotNull(consentFlow.begin(initial, "high"))
        expect(consentFlow.confirm(consentRequest), change.name + " consent setup")
        consentHarness.currentOwner = changedOwner(initial, change)
        expect(!consentFlow.awaitConsent(consentRequest), change.name + " stale consent must be rejected")
        expect(consentFlow.request == null && consentFlow.stage == CouiCastStartFlow.Stage.IDLE,
            change.name + " stale consent must clear pending request")
        expect(!consentHarness.stages.contains(CouiCastStartFlow.Stage.CONSENT),
            change.name + " stale request must not launch consent")

        val readyHarness = Harness(initial)
        val readyFlow = readyHarness.flow
        val readyRequest = checkNotNull(readyFlow.begin(initial, "high"))
        expect(readyFlow.confirm(readyRequest), change.name + " ready setup confirmation")
        expect(readyFlow.awaitConsent(readyRequest), change.name + " ready setup consent")
        expect(readyFlow.delivered(readyRequest), change.name + " ready setup delivery")
        readyHarness.currentOwner = changedOwner(initial, change)
        var starts = 0
        readyFlow.takeStart(true)?.let { starts++ }
        expect(starts == 0, change.name + " stale owner must not start")
        expect(readyFlow.request == null && readyFlow.stage == CouiCastStartFlow.Stage.IDLE,
            change.name + " stale ready callback must clear pending request")
        expect(!readyHarness.stages.contains(CouiCastStartFlow.Stage.STARTING),
            change.name + " stale request must not enter starting")
    }
}

object CouiCastStartFlowContract {
    @JvmStatic
    fun main(args: Array<String>) {
        stageSequenceAndSingleStart()
        existingProjectionStartsFromPreparing()
        cancellationReleasesPendingRequest()
        oldCallbacksCannotChangeNewRequest()
        ownerChangesInvalidateConsentAndReadyCallbacks()
        println("PASS cast start gate: stages, readiness, retries, stale callbacks, owner epochs")
    }
}
