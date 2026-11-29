package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** 首次加载与前台同步共用一个入口；不可见时取消页面取数，回来后立即同步。 */
@Composable
internal fun CouiForegroundRefresh(repository: CouiRepository, state: CouiState) {
    var initialized by remember(repository) { mutableStateOf(false) }
    LaunchedEffect(repository) {
        repository.initialize()
        initialized = true
    }
    if (initialized && state.account != null && !state.demo) {
        CouiPagePolling(30_000, identity = listOf(repository, state.accountEpoch, state.vehicleEpoch)) {
            repository.refreshVisible()
        }
    }
}
