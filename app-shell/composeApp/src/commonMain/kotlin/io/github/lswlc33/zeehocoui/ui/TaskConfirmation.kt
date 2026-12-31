package io.github.lswlc33.zeehocoui.ui

/**
 * Which confirmation copy and controls one task action needs. Kept pure so the single-task
 * branch cannot silently fall back to the one-click copy again.
 */
internal enum class TaskConfirmKind(val showsContent: Boolean, val supported: Boolean = true) {
    Sign(false),
    Claim(false),
    Quick(true),
    SinglePost(true),
    SingleLike(false),
    SingleShare(false),
    SingleUnsupported(false, false),
}

/** `task.single` is the per-task action; its copy and input must follow the selected task code. */
internal fun taskConfirmKind(action: String, code: String): TaskConfirmKind = when (action) {
    "task.sign" -> TaskConfirmKind.Sign
    "task.claim" -> TaskConfirmKind.Claim
    "task.quick" -> TaskConfirmKind.Quick
    "task.single" -> when (code) {
        "1023" -> TaskConfirmKind.SinglePost
        "1026" -> TaskConfirmKind.SingleLike
        "1024" -> TaskConfirmKind.SingleShare
        else -> TaskConfirmKind.SingleUnsupported
    }
    else -> TaskConfirmKind.Quick
}
