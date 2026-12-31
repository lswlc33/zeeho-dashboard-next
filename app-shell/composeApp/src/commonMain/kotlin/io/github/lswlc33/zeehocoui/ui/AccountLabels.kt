package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.profile.profileNicknameFromResponses

/** Stable presentation-only tag: it is derived from the app-local random account id, never UID/token. */
internal fun stableAccountFallbackNumber(id: String): Int {
    var hash = 2166136261L
    id.encodeToByteArray().forEach { byte ->
        hash = ((hash xor (byte.toLong() and 0xffL)) * 16777619L) and 0xffffffffL
    }
    return (hash % 999_999L).toInt() + 1
}

/** Prefer the verified nickname; old local names are only a fallback when no nickname exists. */
internal fun accountNameForLabel(state: AppState, id: String): String? {
    val account = state.accounts.firstOrNull { it.id == id } ?: return null
    return account.confirmedName.takeIf { it.isNotBlank() }
        ?: account.takeIf { it.id == state.currentAccountId }
            ?.let { profileNicknameFromResponses(state).takeIf(String::isNotBlank) }
        ?: account.name.takeIf { it.isNotBlank() }
}
