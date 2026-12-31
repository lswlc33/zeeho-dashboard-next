package io.github.lswlc33.zeehocoui.data

/** Publication after durable shared readback. Restore/validate canonical before native readback;
 * every failure closes authority again and leaves rollback policy with the caller. */
public fun <T> publishAndroidRecovery(
    recoveryRequired: Boolean,
    restoreBeforePublication: () -> Unit,
    validateCanonicalAndReopen: () -> Unit,
    reblock: () -> Unit,
    publish: () -> T,
): T = try {
    restoreBeforePublication()
    if (recoveryRequired) validateCanonicalAndReopen()
    publish()
} catch (failure: Exception) {
    if (recoveryRequired) {
        try { reblock() } catch (gateFailure: Exception) { failure.addSuppressed(gateFailure) }
    }
    throw failure
}
