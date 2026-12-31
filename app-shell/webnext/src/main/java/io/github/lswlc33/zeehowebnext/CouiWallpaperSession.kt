package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/** 只观察原生已提交的代次。列表同步晚于 StateFlow 发布时继续等待，绝不复活旧回执。 */
@Composable
internal fun rememberWallpaperSession(state: CouiState): NativeStore.Session? {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    val identity = listOf(state.demo, state.account, owner, state.selectedVin, state.accountEpoch, state.vehicleEpoch)
    var session by remember(identity) { mutableStateOf<NativeStore.Session?>(null) }
    LaunchedEffect(identity) {
        while (true) {
            val current = NativeStore.receiptSnapshot()?.takeIf { wallpaperSessionMatches(state, it) }
            if (current?.epoch != session?.epoch || current?.vehicleEpoch != session?.vehicleEpoch || current == null) session = current
            delay(200)
        }
    }
    return session
}
